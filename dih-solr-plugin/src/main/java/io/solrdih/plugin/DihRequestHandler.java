package io.solrdih.plugin;

import io.solrdih.DihException;
import io.solrdih.compat.Solr8Extensions;
import io.solrdih.config.DeltaRules;
import io.solrdih.config.DihConfig;
import io.solrdih.config.DihConfigParser;
import io.solrdih.engine.Checkpoints;
import io.solrdih.engine.Document;
import io.solrdih.engine.DocumentWriter;
import io.solrdih.engine.FileStateStore;
import io.solrdih.engine.ImportRequest;
import io.solrdih.engine.ImportRun;
import io.solrdih.engine.ImportStatus.Outcome;
import io.solrdih.engine.ImportStatus;
import io.solrdih.engine.PreviewWriter;
import io.solrdih.engine.SchemaView;
import io.solrdih.engine.Variables;
import io.solrdih.jdbc.JdbcRowSource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.apache.solr.common.SolrException.ErrorCode;
import org.apache.solr.common.SolrException;
import org.apache.solr.common.SolrInputDocument;
import org.apache.solr.common.SolrInputField;
import org.apache.solr.common.params.CommonParams;
import org.apache.solr.common.params.ModifiableSolrParams;
import org.apache.solr.common.params.SolrParams;
import org.apache.solr.common.util.ContentStreamBase;
import org.apache.solr.common.util.EnvUtils;
import org.apache.solr.common.util.ExecutorUtil;
import org.apache.solr.common.util.NamedList;
import org.apache.solr.common.util.SolrNamedThreadFactory;
import org.apache.solr.core.CloseHook;
import org.apache.solr.core.SolrCore;
import org.apache.solr.handler.RequestHandlerBase;
import org.apache.solr.request.SolrQueryRequest;
import org.apache.solr.response.RawResponseWriter;
import org.apache.solr.response.SolrQueryResponse;
import org.apache.solr.schema.IndexSchema;
import org.apache.solr.schema.SchemaField;
import org.apache.solr.security.AuthorizationContext;
import org.apache.solr.util.plugin.SolrCoreAware;

/**
 * The {@code /dataimport} endpoint. It keeps the Solr 8 request and response fields and adds a
 * {@code run} section with an id and an explicit outcome.
 *
 * <p>The {@code deltaRules} default can name a file with separate delta SQL. {@code checkpoint} is
 * {@code strict}, or {@code legacy} for Solr 8's rules on when the last index time is saved. With
 * {@code allowGet=false}, only POST can start, abort or reload.
 *
 * <p>The {@code config} default names the XML. If the system property {@code dih.config.dir} is
 * set, the file is read from that directory; otherwise from the core's configuration.
 */
public class DihRequestHandler extends RequestHandlerBase implements SolrCoreAware {
  /**
   * The run that owns each core's index, so two handlers cannot import into one core together. A
   * handler with {@code parallel=true} only waits for itself. That is how Solr 8 worked, so it is the
   * default for handlers that use the class name from Solr 8.
   */
  private static final Map<String, ImportRun> ACTIVE = new ConcurrentHashMap<>();

  private static final Set<String> READ_ONLY = Set.of("status", "show-config");
  private static final int MAX_PREVIEW = 1000;

  private static final DateTimeFormatter TIME =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT).withZone(ZoneOffset.UTC);

  private SolrCore core;
  private ExecutorService worker;
  private volatile DihConfig config;
  private volatile DeltaRules deltaRules = DeltaRules.NONE;
  private volatile String configError;
  private Checkpoints checkpoints;
  private String lock;
  /** The latest run, which may be a preview. */
  private volatile ImportRun current;
  /** The latest import. Previews are left out, so they cannot be taken for an import's result. */
  private volatile ImportRun last;
  private final Map<String, ImportStatus> history =
      new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, ImportStatus> eldest) {
          return size() > 100;
        }
      };
  private final Map<String, Object> coreSession = new ConcurrentHashMap<>();

  @Override
  public void inform(SolrCore core) {
    this.core = core;
    worker =
        ExecutorUtil.newMDCAwareSingleThreadExecutor(
            new SolrNamedThreadFactory("dih-" + core.getName()));
    // An entry kept from Solr 8 often fixes clean to false. With strict, its full imports would then
    // never save the time that its delta imports need.
    boolean solr8 = getClass() != DihRequestHandler.class;
    String mode = setting("checkpoint", solr8 ? "legacy" : "strict");
    if (!Set.of("strict", "legacy").contains(mode)) {
      throw new SolrException(ErrorCode.SERVER_ERROR, "checkpoint must be strict or legacy");
    }
    String file = getPluginInfo().name.replaceAll("[^A-Za-z0-9_-]", "_") + ".properties";
    checkpoints =
        new Checkpoints(
            new FileStateStore(Path.of(core.getDataDir(), "dih", file)), "legacy".equals(mode));
    lock =
        core.getName()
            + (Boolean.parseBoolean(setting("parallel", String.valueOf(solr8))) ? getPluginInfo().name : "");
    load();
    core.addCloseHook(
        new CloseHook() {
          @Override
          public void preClose(SolrCore c) {
            stop();
          }
        });
  }

  /** Ends a run before its core goes away. */
  private void stop() {
    ImportRun run = current;
    if (run != null) {
      run.cancel();
    }
    worker.shutdown();
    try {
      worker.awaitTermination(30, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public void handleRequestBody(SolrQueryRequest req, SolrQueryResponse rsp) {
    rsp.setHttpCaching(false);
    SolrParams p = req.getParams();
    rejectUnsafe(p);
    String command = command(req.getOriginalParams());
    if (!READ_ONLY.contains(command)
        && !Boolean.parseBoolean(setting("allowGet", "true"))
        && !"POST".equals(req.getHttpMethod())) {
      throw new SolrException(ErrorCode.FORBIDDEN, "Use POST for " + command);
    }
    if (command.equals("show-config")) {
      showConfig(req, rsp);
      return;
    }
    rsp.add("command", command);

    String message = "";
    ImportStatus s = null;
    switch (command) {
      case "status" -> s = find(p.get("run"));
      case "full-import", "import", "delta-import" -> {
        Started started = start(command, req);
        message = started.message;
        s = started.status;
        if (started.preview != null) {
          rsp.add("mode", "debug");
          rsp.add("documents", started.preview.documents().stream().map(DihRequestHandler::shown).toList());
        }
      }
      case "abort" -> s = cancel(p.get("run"));
      case "reload-config" -> {
        message = reload();
        s = find(null);
      }
      default -> throw new SolrException(ErrorCode.BAD_REQUEST, "Unknown command: " + command);
    }

    rsp.add("status", s != null && s.outcome() == Outcome.RUNNING ? "busy" : "idle");
    rsp.add("importResponse", message);
    rsp.add("statusMessages", s == null ? Map.of() : messages(s));
    if (s != null) {
      Map<String, Object> r = new LinkedHashMap<>();
      r.put("id", s.runId());
      r.put("command", s.mode().command());
      r.put("outcome", s.outcome().name().toLowerCase(Locale.ROOT));
      if (s.finished() != null) {
        r.put("milliseconds", timings(s));
      }
      if (s.error() != null) {
        r.put("error", s.error());
      }
      if (!s.warnings().isEmpty()) {
        r.put("warnings", s.warnings());
      }
      rsp.add("run", r);
    } else {
      addInterrupted(rsp);
    }
    rsp.add("checkpoints", checkpoints.times());
    if (!checkpoints.needRebuild().isEmpty() && (s == null || s.outcome() != Outcome.RUNNING)) {
      rsp.add("rebuildRequired", checkpoints.needRebuild());
    }
    DihConfig c = config;
    rsp.add("entities", c == null ? List.of() : c.entities().stream().map(e -> e.name()).toList());
    if (configError != null) {
      rsp.add("configError", configError);
    }
  }

  /**
   * Must see the same command as {@link #getPermissionName}. So the command cannot come from the
   * handler's defaults or a JSON body, which Solr adds only after it has checked the permission.
   */
  private static String command(SolrParams p) {
    String command = p == null ? null : p.get("command");
    return command == null ? "status" : command;
  }

  /** The latest run, or the one a client is waiting for. Null if there has been none. */
  private ImportStatus find(String id) {
    if (id == null) {
      ImportRun run = last;
      return run == null ? null : run.status();
    }
    synchronized (history) {
      ImportStatus s = history.get(id);
      if (s != null) {
        return s;
      }
    }
    Checkpoints.Interrupted i = last == null ? checkpoints.interrupted() : null;
    if (i != null && i.id().equals(id)) {
      return null; // reported from the saved state
    }
    throw new SolrException(
        ErrorCode.NOT_FOUND, "Run " + id + " is unknown. Solr or the core may have restarted.");
  }

  private void showConfig(SolrQueryRequest req, SolrQueryResponse rsp) {
    try (InputStream in = open(configName())) {
      String xml = Redaction.hideSecrets(new String(in.readAllBytes(), StandardCharsets.UTF_8));
      ModifiableSolrParams raw = new ModifiableSolrParams(req.getParams());
      raw.set(CommonParams.WT, "raw"); // plain XML, as in Solr 8
      req.setParams(raw);
      rsp.add(RawResponseWriter.CONTENT, new ContentStreamBase.StringStream(xml));
    } catch (IOException | DihException e) {
      throw new SolrException(ErrorCode.SERVER_ERROR, "Cannot read the DIH configuration", e);
    }
  }

  /** Reports a run that the last process did not finish. */
  private void addInterrupted(SolrQueryResponse rsp) {
    Checkpoints.Interrupted i = checkpoints.interrupted();
    if (i != null) {
      Map<String, Object> r = new LinkedHashMap<>();
      r.put("id", i.id());
      r.put("outcome", "interrupted");
      r.put("command", i.command());
      r.put("started", i.started());
      rsp.add("run", r);
    }
  }

  /** The XML can run SQL, so a request may choose neither its text nor its location. */
  private void rejectUnsafe(SolrParams p) {
    if (p.get("dataConfig") != null) {
      throw new SolrException(ErrorCode.FORBIDDEN, "The dataConfig parameter is not accepted");
    }
    String wanted = p.get("config");
    if (wanted != null && !wanted.equals(configName())) {
      throw new SolrException(ErrorCode.FORBIDDEN, "The config parameter cannot be changed");
    }
    for (String name : List.of("deltaRules", "checkpoint", "allowGet", "parallel")) {
      if (p.get(name) != null && !p.get(name).equals(setting(name, null))) {
        throw new SolrException(
            ErrorCode.FORBIDDEN, "The " + name + " parameter cannot be changed");
      }
    }
  }

  /** What a start request led to. The status is the active run's if the core was busy. */
  private record Started(String message, ImportStatus status, PreviewWriter preview) {}

  private Started start(String command, SolrQueryRequest req) {
    SolrParams p = req.getParams();
    DihConfig c = config;
    if (c == null) {
      throw new SolrException(ErrorCode.SERVER_ERROR, configError);
    }
    boolean optimize = p.getBool("optimize", false);
    String[] entities = p.getParams("entity");
    Map<String, Object> parameters = new HashMap<>();
    for (Iterator<String> i = p.getParameterNamesIterator(); i.hasNext(); ) {
      String name = i.next();
      String[] values = p.getParams(name);
      parameters.put(name, values.length == 1 ? values[0] : List.of(values));
    }
    boolean delta = "delta-import".equals(command);
    // A handler default for clean is meant for full imports. A delta that deleted everything
    // first would lose every unchanged document, so it must be asked for in the request itself.
    boolean clean =
        delta
            ? req.getOriginalParams().get("clean") != null && p.getBool("clean", false)
            : p.getBool("clean", "full-import".equals(command)); // Solr 8: "import" does not clean
    boolean preview = p.getBool("debug", false);
    boolean asksForCommit =
        req.getOriginalParams().get("commit") != null && p.getBool("commit", false);
    if (preview && (asksForCommit || optimize)) {
      // Solr 8 wrote the sample to the live index here.
      throw new SolrException(
          ErrorCode.BAD_REQUEST, "debug only shows documents, so it cannot be used with commit");
    }
    long rows = p.getLong("rows", preview ? 10 : Long.MAX_VALUE);
    long skip = p.getLong("start", 0);
    if (skip < 0 || rows < 0 || (preview && rows > MAX_PREVIEW)) {
      throw new SolrException(
          ErrorCode.BAD_REQUEST,
          "start and rows cannot be negative, and debug shows at most " + MAX_PREVIEW + " rows");
    }
    ImportRequest request =
        new ImportRequest(
            delta ? ImportRequest.Mode.DELTA : ImportRequest.Mode.FULL,
            clean,
            optimize || p.getBool("commit", true),
            optimize,
            entities == null ? Set.of() : Set.of(entities),
            parameters,
            skip,
            rows);
    Variables v = new Variables(this::setting);
    parameters.forEach(
        (name, value) -> {
          v.set("dataimporter.request." + name, value);
          v.set("dih.request." + name, value);
        });
    ImportRun run =
        new ImportRun(
            c,
            deltaRules,
            request,
            v,
            schema(core.getLatestSchema()),
            JdbcRowSource.factory(core.getResourceLoader().getClassLoader()),
            preview ? checkpoints.copy() : checkpoints,
            new Solr8Extensions(core.getResourceLoader().getClassLoader(), core),
            preview ? new ConcurrentHashMap<>(coreSession) : coreSession);

    ImportRun owner =
        ACTIVE.compute(
            lock,
            (k, old) -> old != null && old.status().outcome() == Outcome.RUNNING ? old : run);
    if (owner != run) {
      return new Started("A command is still running...", owner.status(), null);
    }
    PreviewWriter shown = preview ? new PreviewWriter() : null;
    try {
      DocumentWriter writer = preview ? shown : new CoreWriter(core, p);
      current = run;
      if (!preview) {
        last = run;
        synchronized (history) {
          history.put(run.status().runId(), run.status());
        }
      }
      Runnable job =
          () -> {
            try {
              run.execute(writer);
            } finally {
              ACTIVE.remove(lock, run);
            }
          };
      if (preview || p.getBool("synchronous", false)) {
        worker.submit(job).get();
      } else {
        worker.execute(job);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new SolrException(ErrorCode.SERVER_ERROR, "Interrupted; the import is still running");
    } catch (Exception e) {
      ACTIVE.remove(lock, run);
      throw new SolrException(ErrorCode.SERVER_ERROR, "Cannot start the import", e);
    }
    return new Started("", run.status(), shown);
  }

  /** Cancels the active run. With an id, only that run, so a client cannot stop a later one. */
  private ImportStatus cancel(String id) {
    ImportStatus wanted = find(id);
    ImportRun run = current;
    if (run != null && (id == null || run.status().runId().equals(id))) {
      run.cancel();
    }
    return wanted;
  }

  private String reload() {
    ImportRun run = last;
    if (run != null && run.status().outcome() == Outcome.RUNNING) {
      return "Configuration NOT Re-loaded...Data Importer is busy.";
    }
    load();
    return configError == null
        ? "Configuration Re-loaded sucessfully" // Solr 8's spelling, which callers may match
        : "Configuration NOT Re-loaded: " + configError;
  }

  /** A broken XML must not stop the core from loading, so the problem is kept and reported. */
  private void load() {
    try (InputStream in = open(configName())) {
      if (initArgs.get("defaults") instanceof NamedList<?> d && d.get("datasource") != null) {
        throw new DihException("a datasource in the handler defaults is not supported yet");
      }
      DihConfig parsed = DihConfigParser.parse(in);
      DeltaRules rules = DeltaRules.NONE;
      String name = setting("deltaRules", null);
      if (name != null) {
        try (InputStream r = open(name)) {
          rules = DeltaRules.parse(r);
        }
      }
      rules.apply(parsed); // finds rules that do not fit the XML now, not at the next import
      deltaRules = rules;
      config = parsed;
      configError = null;
    } catch (IOException | DihException e) {
      config = null;
      configError = "Cannot load the DIH configuration: " + e.getMessage();
    }
  }

  private InputStream open(String name) throws IOException {
    if (name == null) {
      throw new DihException("The handler has no config default");
    }
    String dir = EnvUtils.getProperty("dih.config.dir");
    if (dir == null) {
      return core.getResourceLoader().openResource(name);
    }
    Path base = Path.of(dir).toRealPath();
    Path file = base.resolve(name).toRealPath();
    if (!file.startsWith(base)) {
      throw new DihException("The config file is outside dih.config.dir");
    }
    return Files.newInputStream(file);
  }

  private String configName() {
    return setting("config", null);
  }

  /** Reads one of the handler's own settings. Requests cannot change them. */
  private String setting(String name, String normal) {
    String fixed = invariants == null ? null : invariants.get(name);
    return fixed != null ? fixed : defaults == null ? normal : defaults.get(name, normal);
  }

  private String setting(String name) {
    Properties p = core.getCoreDescriptor().getSubstitutableProperties();
    String v = p == null ? null : p.getProperty(name);
    return v != null ? v : EnvUtils.getProperty(name);
  }

  /** A preview document. Solr cannot write the java.sql dates in it to a response. */
  private static SolrInputDocument shown(Document document) {
    SolrInputDocument d = CoreWriter.convert(document);
    readable(d);
    return d;
  }

  private static void readable(SolrInputDocument d) {
    for (SolrInputField f : d) {
      if (f.getValue() instanceof Collection<?> c) {
        f.setValue(c.stream().map(DihRequestHandler::readable).toList());
      } else {
        f.setValue(readable(f.getValue()));
      }
    }
    if (d.hasChildDocuments()) {
      d.getChildDocuments().forEach(DihRequestHandler::readable);
    }
  }

  private static Object readable(Object v) {
    return v instanceof java.sql.Date || v instanceof java.sql.Time ? v.toString() : v;
  }

  private static SchemaView schema(IndexSchema schema) {
    return name -> {
      SchemaField f = schema.getFieldOrNull(name);
      if (f == null) {
        f =
            schema.getFields().values().stream()
                .filter(x -> x.getName().equalsIgnoreCase(name))
                .findFirst()
                .orElse(null);
      }
      boolean ignored = f != null && !f.indexed() && !f.stored() && !f.hasDocValues();
      return f == null || ignored ? null : new SchemaView.Field(f.getName(), f.multiValued(), f.getType().getTypeName());
    };
  }

  /** The labels Solr 8 used, which existing polling jobs may read. */
  private static Map<String, String> messages(ImportStatus s) {
    Map<String, String> m = new LinkedHashMap<>();
    if (s.outcome() == Outcome.RUNNING) {
      m.put("Time Elapsed", time(s.elapsed()));
    }
    m.put("Total Requests made to DataSource", "" + s.queries());
    m.put("Total Rows Fetched", "" + s.rows());
    m.put("Total Documents Processed", "" + s.documents());
    m.put("Total Documents Skipped", "" + s.skipped());
    if (s.failed() > 0) {
      m.put("Total Documents Failed", "" + s.failed());
    }
    boolean delta = s.mode() == ImportRequest.Mode.DELTA;
    m.put(delta ? "Delta Dump started" : "Full Dump Started", TIME.format(s.started()));
    if (delta) {
      m.put("Identifying Delta", TIME.format(s.started()));
      if (s.identified() != null) {
        m.put("Deltas Obtained", TIME.format(s.identified()));
        m.put("Building documents", TIME.format(s.identified()));
        m.put("Total Changed Documents", "" + s.changed());
      }
    }
    switch (s.outcome()) {
      case COMPLETED ->
          m.put(
              "",
              "Indexing completed. Added/Updated: "
                  + s.documents()
                  + " documents. Deleted "
                  + s.deleted()
                  + " documents.");
      case FAILED -> m.put("", "Indexing failed." + leftovers(s));
      case CANCELLED -> {
        m.put("Aborted", TIME.format(s.finished()));
        m.put("", "Indexing aborted." + leftovers(s));
      }
      case RUNNING -> {}
    }
    Instant committed = s.committed();
    if (committed != null) {
      m.put("Committed", TIME.format(committed));
    }
    if (s.finished() != null) {
      m.put("Time taken", time(s.elapsed()));
    }
    return m;
  }

  private static Map<String, Long> timings(ImportStatus s) {
    Map<String, Long> m = new LinkedHashMap<>();
    Instant from = s.started();
    if (s.identified() != null) {
      m.put("findChanges", Duration.between(from, s.identified()).toMillis());
      from = s.identified();
    }
    if (s.committed() != null) {
      m.put("readAndWrite", Duration.between(from, s.written()).toMillis());
      m.put("commit", Duration.between(s.written(), s.committed()).toMillis());
    }
    m.put("total", s.elapsed().toMillis());
    return m;
  }

  private static String leftovers(ImportStatus s) {
    if (s.cleaned() != null) {
      return " Old documents were already deleted. Run a clean full import again.";
    }
    return s.documents() > 0 || s.deleted() > 0
        ? " Changes already sent were not rolled back and may appear after the next commit."
        : " The index was not changed.";
  }

  private static String time(Duration d) {
    return String.format(
        Locale.ROOT,
        "%d:%02d:%02d.%03d",
        d.toHours(), d.toMinutesPart(), d.toSecondsPart(), d.toMillisPart());
  }

  @Override
  public Name getPermissionName(AuthorizationContext ctx) {
    return switch (command(ctx.getParams())) {
      case "status" -> Name.READ_PERM;
      case "show-config" -> Name.CONFIG_READ_PERM;
      case "reload-config" -> Name.CONFIG_EDIT_PERM;
      default -> Name.UPDATE_PERM;
    };
  }

  @Override
  public String getDescription() {
    return "Runs Solr 8 Data Import Handler configurations";
  }
}
