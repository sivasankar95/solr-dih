package io.solrdih.engine;

import io.solrdih.DihException;
import io.solrdih.DihException.Kind;
import io.solrdih.config.DeltaRules;
import io.solrdih.config.DihConfig;
import io.solrdih.config.DihConfig.DataSourceDef;
import io.solrdih.config.DihConfig.EntityDef;
import io.solrdih.config.DihConfig.FieldDef;
import io.solrdih.engine.ImportStatus.Outcome;
import io.solrdih.transform.Transformers;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One full or delta import. Everything that can be checked is checked before the clean step deletes
 * anything. A failed or cancelled run does not commit, and does not roll back either, because a
 * rollback would also discard other clients' uncommitted updates.
 */
public final class ImportRun {
  private static final Logger log = LoggerFactory.getLogger(ImportRun.class);

  final DihConfig config;
  final ImportRequest request;
  final Variables variables;
  final Map<String, Object> session = new HashMap<>();
  final Map<String, Object> coreSession;

  private final SchemaView schema;
  private final RowSource.Factory sources;
  private final Extensions extensions;
  private final Checkpoints checkpoints;
  private final DeltaRules rules;
  private final ImportStatus status;
  private final Map<String, String> times = new HashMap<>();
  private final List<RowSource> open = new ArrayList<>();
  private final List<EntityState> states = new ArrayList<>();
  /** Rows of the entities above the one being read, nearest first. */
  private final Deque<Map.Entry<EntityState, Map<String, Object>>> ancestors = new ArrayDeque<>();
  private DocumentWriter writer;
  private Extensions.Listener onStart;
  private Extensions.Listener onEnd;
  private Extensions.Listener onError;
  private boolean changedByCode;
  /** Entities whose last clean step had not finished when this run started. */
  private List<String> incomplete = List.of();
  private volatile boolean cancelled;

  /** @param coreSession values that custom code keeps between imports; must be thread safe */
  public ImportRun(
      DihConfig config,
      DeltaRules rules,
      ImportRequest request,
      Variables variables,
      SchemaView schema,
      RowSource.Factory sources,
      Checkpoints checkpoints,
      Extensions extensions,
      Map<String, Object> coreSession) {
    this.config = rules.apply(config);
    this.rules = rules;
    this.request = request;
    this.variables = variables;
    this.schema = schema;
    this.sources = sources;
    this.checkpoints = checkpoints;
    this.extensions = extensions;
    this.coreSession = coreSession;
    this.status = new ImportStatus(request.mode());
  }

  public ImportStatus status() {
    return status;
  }

  public void cancel() {
    cancelled = true;
    List<RowSource> running;
    synchronized (open) {
      running = List.copyOf(open);
    }
    running.forEach(RowSource::cancel);
  }

  /**
   * Checks the configuration, classes, scripts and connections without changing anything. Use a run
   * either for this or for {@link #execute}.
   *
   * @throws DihException if an import would fail before it starts
   */
  public void validate() {
    try {
      checkpoints.setVariables(variables, config, new Date());
      prepareAll();
    } finally {
      closeSources();
    }
  }

  /** Runs to the end and reports the result in the status instead of throwing. */
  public ImportStatus execute(DocumentWriter target) {
    writer = target;
    boolean begun = false;
    try (target) {
      Date start = new Date();
      checkpoints.setVariables(variables, config, start);
      List<EntityState> roots = prepareAll();
      requireCompleteIndex(roots);
      boolean wasEmpty = target.isEmpty();
      stopIfCancelled();
      checkpoints.begin(status.runId(), request.mode().command());
      begun = true;
      notify(onStart, null);
      if (request.clean()) {
        incomplete = checkpoints.needRebuild();
        checkpoints.markRebuild(names(roots));
        clean(roots);
      }
      if (roots.size() == config.entities().size()) {
        times.put("last_index_time", Checkpoints.format(config, start));
      }
      for (EntityState root : roots) {
        times.put(
            root.def.name() + ".last_index_time", Checkpoints.format(config, new Date()));
        if (request.mode() == ImportRequest.Mode.FULL) {
          read(root, null, null, true, false);
        } else if (rules.rule(root.def.name()) != null) {
          deltaByRule(root, rules.rule(root.def.name()));
        } else {
          deltaByXml(root);
        }
        String after = root.def.attribute("postImportDeleteQuery");
        if (request.clean() && after != null) {
          target.deleteByQuery(variables.replace(after));
        }
      }
      stopIfCancelled();
      // Solr 8 also skips the commit when a non-clean run changed nothing.
      boolean changed = status.documents() > 0 || status.deleted() > 0 || changedByCode;
      if (request.commit() && (request.clean() || changed)) {
        status.markWritten();
        target.commit(request.optimize());
        status.markCommitted();
      }
      notify(onEnd, null);
      closeSources();
      saveCheckpoint(roots, wasEmpty, changed);
    } catch (Exception | LinkageError e) {
      closeSources();
      if (begun) {
        try {
          checkpoints.end();
        } catch (RuntimeException second) {
          log.warn("Cannot record that import {} ended", status.runId(), second);
        }
      }
      if (cancelled && status.committed() == null) {
        status.finish(Outcome.CANCELLED, null);
        return status;
      }
      log.error("Import {} failed", status.runId(), e);
      try {
        notify(onError, e instanceof Exception x ? x : new DihException(e.toString(), e));
      } catch (RuntimeException | LinkageError second) {
        log.warn("The onError listener failed", second);
      }
      status.finish(Outcome.FAILED, e.getMessage() == null ? e.toString() : e.getMessage());
      return status;
    }
    status.finish(Outcome.COMPLETED, null);
    return status;
  }

  private static List<String> names(List<EntityState> roots) {
    return roots.stream().map(r -> r.def.name()).toList();
  }

  /**
   * A delta cannot bring back unchanged documents that an unfinished clean step deleted. Its commit
   * would also make those deletions visible, which Solr 8 prevented with a rollback.
   */
  private void requireCompleteIndex(List<EntityState> roots) {
    if (request.mode() == ImportRequest.Mode.FULL) {
      return;
    }
    List<String> missing = new ArrayList<>(checkpoints.needRebuild());
    missing.retainAll(names(roots));
    if (!missing.isEmpty()) {
      throw new DihException(
          "A clean import of " + missing + " did not finish, so documents are missing. Run a full"
              + " import with clean=true first.");
    }
  }

  private void saveCheckpoint(List<EntityState> roots, boolean wasEmpty, boolean changed) {
    boolean full = request.mode() == ImportRequest.Mode.FULL;
    boolean save;
    if (request.limited()) {
      save = false; // the rows that were left out have not been indexed
    } else if (checkpoints.legacy()) {
      save = request.clean() || changed;
    } else if (status.committed() == null) {
      save = false;
    } else {
      // A full import into existing documents does not see which source rows are gone.
      save = full ? request.clean() || wasEmpty : !request.clean();
    }
    try {
      checkpoints.succeed(save ? times : Map.of(), rebuilt(roots));
    } catch (DihException e) {
      throw new DihException(
          "The index was updated, but the checkpoint was not saved. The next delta import repeats"
              + " these changes. " + e.getMessage(), e);
    }
    if (save && status.failed() > 0) {
      status.warn(
          status.failed() + " documents failed. Delta imports will not retry them until their"
              + " source rows change again.");
    }
  }

  /** The entities that need no rebuild after this successful run. */
  private List<String> rebuilt(List<EntityState> roots) {
    if (!request.clean()) {
      return List.of();
    }
    if (request.mode() == ImportRequest.Mode.FULL && !request.limited()) {
      return names(roots);
    }
    // A clean delta or a limited import leaves documents out on purpose. Solr 8 still allowed the
    // next delta, unless an earlier import had not finished.
    return checkpoints.legacy()
        ? names(roots).stream().filter(n -> !incomplete.contains(n)).toList()
        : List.of();
  }

  private void notify(Extensions.Listener listener, Exception failure) {
    if (listener != null) {
      listener.onEvent(new RowContext(this, null, null, process(request.mode() == ImportRequest.Mode.DELTA)), failure);
    }
  }

  // ---- Checks that run before anything is deleted ----

  private List<EntityState> prepareAll() {
    if (!config.unsupported().isEmpty()) {
      throw new DihException("Not supported yet: " + String.join("; ", config.unsupported()));
    }
    List<EntityDef> selected = config.entities();
    if (!request.entities().isEmpty()) {
      selected = selected.stream().filter(e -> request.entities().contains(e.name())).toList();
      if (selected.size() != request.entities().size()) {
        throw new DihException("Unknown entity in " + request.entities());
      }
    }
    config.functions().forEach((n, c) -> variables.addFunction(n, extensions.evaluator(c)));
    onStart = listener("onImportStart");
    onEnd = listener("onImportEnd");
    onError = listener("onError");
    List<EntityState> roots = selected.stream().map(this::prepare).toList();
    List<RowSource> all;
    synchronized (open) {
      all = List.copyOf(open);
    }
    all.forEach(RowSource::check);
    for (EntityState root : roots) {
      DeltaRules.Rule rule = rules.rule(root.def.name());
      if (rule != null) {
        // Taken before reading, so that later changes are found again next time.
        times.put(root.def.name() + ".cutoff", cutoff(root, rule));
      }
    }
    return roots;
  }

  private Extensions.Listener listener(String event) {
    String name = config.documentAttributes().get(event);
    return name == null ? null : extensions.listener(name);
  }

  private EntityState prepare(EntityDef e) {
    String input = e.readsLines() ? "url" : "query";
    if (e.attribute(input) == null) {
      throw new DihException("Entity '" + e.name() + "' has no " + input);
    }
    List<Map<String, String>> attributes = new ArrayList<>();
    Map<String, String> types = new HashMap<>();
    for (FieldDef f : e.fields()) {
      Map<String, String> a = new LinkedHashMap<>(f.attributes());
      a.put("name", f.name());
      SchemaView.Field field = f.name().contains("${") ? null : schema.field(f.name());
      if (field != null) {
        a.put("name", field.name());
        a.put("type", field.type());
        a.put("multiValued", String.valueOf(field.multiValued()));
      } else if (!f.name().startsWith("$") && !f.name().contains("${")) {
        // Solr 8 allows this, and many files use such columns only as input to a transformer.
        status.warn(
            "Entity '" + e.name() + "': the schema has no field '" + f.name()
                + "', or ignores it, so it is not indexed");
      }
      if (a.get("type") != null) {
        types.put(f.column(), a.get("type"));
      }
      attributes.add(a);
    }
    List<RowTransformer> chain = new ArrayList<>();
    for (String name : Transformers.names(e.attribute("transformer"))) {
      RowTransformer t = Transformers.builtIn(name);
      chain.add(t != null ? t : extensions.transformer(name, config));
    }
    // One source per entity, so a child query never shares its parent's open cursor.
    EntityState state =
        new EntityState(e, openSource(e.attribute("dataSource"), types), chain, attributes);
    if (e.readsLines() != state.source instanceof FileRowSource) {
      throw new DihException(
          "Entity '" + e.name() + "': LineEntityProcessor and FileDataSource only work together");
    }
    if (state.source instanceof FileRowSource files && config.entities().contains(e)) {
      files.requireFile(variables.replace(e.attribute("url")));
    }
    synchronized (open) {
      states.add(state);
    }
    e.children().forEach(c -> state.children.add(prepare(c)));
    return state;
  }

  private RowSource openSource(String name, Map<String, String> types) {
    DataSourceDef d = config.dataSource(name);
    if (d == null && name != null && config.dataSource(null) != null) {
      // Existing files rely on this, so it cannot be an error. It often is a spelling mistake.
      status.warn(
          "Data source '" + name + "' is not defined. The one without a name is used, as in Solr 8.");
      d = config.dataSource(null);
    }
    if (d == null) {
      throw new DihException("Data source '" + name + "' is not defined");
    }
    Map<String, String> resolved = new LinkedHashMap<>();
    d.attributes().forEach((k, v) -> {
      for (String variable : Variables.namesIn(v)) {
        if (variables.lookup(variable) == null) {
          throw new DihException("Data source setting '" + variable + "' has no value");
        }
      }
      resolved.put(k, variables.replace(v));
    });
    RowSource source =
        resolved.getOrDefault("type", "").endsWith("FileDataSource")
            ? new FileRowSource(resolved)
            : sources.create(new DataSourceDef(d.name(), resolved), types);
    synchronized (open) {
      open.add(source);
    }
    return source;
  }

  RowSource openExtraSource(EntityDef entity, String name) {
    return openSource(entity == null ? name : entity.attribute("dataSource"), Map.of());
  }

  // ---- Finding what changed ----

  private static RowContext.Process process(boolean delta) {
    return delta ? RowContext.Process.DELTA_DUMP : RowContext.Process.FULL_DUMP;
  }

  /** Runs one of the XML's delta queries, if the entity has it. */
  void eachRow(
      EntityState e, String attribute, boolean transform, Consumer<Map<String, Object>> action) {
    String sql = e.def.attribute(attribute);
    if (sql == null) {
      return;
    }
    RowContext context = new RowContext(this, e, null, RowContext.Process.FIND_DELTA);
    try (RowSource.Rows rows = e.query(variables.replace(sql), status)) {
      for (Map<String, Object> row = rows.next(); row != null; row = rows.next()) {
        stopIfCancelled();
        // Solr 8 used only the first row when a transformer split a key row.
        List<Map<String, Object>> out =
            transform ? transform(e, context, onError(e), row) : List.of(row);
        if (!out.isEmpty()) {
          status.rows.incrementAndGet();
          action.accept(out.get(0));
        }
      }
    } finally {
      if (transform) {
        variables.popRow(e.def.name());
      }
    }
  }

  private void deltaByXml(EntityState root) {
    log.info("Entity '{}': delta import with the queries in the XML", root.def.name());
    String deleteQuery = config.documentAttributes().get("deleteQuery");
    if (deleteQuery != null) {
      writer.deleteByQuery(deleteQuery);
      changedByCode = true;
    }
    if (!hasDeltaQueries(root.def)) {
      status.warn(
          "Entity '" + root.def.name() + "' has no delta queries or delta rules, so its changes"
              + " are not found");
    }
    DeltaKeys keys = new DeltaKeys(this);
    var changed = keys.collect(root);
    status.changed.addAndGet(changed.size());
    status.markIdentified();
    for (Map<String, Object> row : keys.deleted) {
      writer.deleteById(DeltaKeys.key(root, row).toString());
      status.deleted.incrementAndGet();
    }
    for (Map<String, Object> key : limit(changed)) {
      variables.setDelta(key);
      root.restartZippers();
      read(root, null, null, true, true);
    }
    variables.setDelta(Map.of());
  }

  private <T> List<T> limit(Collection<T> keys) {
    return keys.stream().skip(request.start()).limit(request.rows()).toList();
  }

  private static boolean hasDeltaQueries(EntityDef e) {
    return e.attribute("deltaQuery") != null
        || e.attribute("deletedPkQuery") != null
        || e.children().stream().anyMatch(ImportRun::hasDeltaQueries);
  }

  private String cutoff(EntityState root, DeltaRules.Rule rule) {
    try (RowSource.Rows rows = root.query(variables.replace(rule.cutoffQuery()), status)) {
      Map<String, Object> row = rows.next();
      String time = Checkpoints.requireTime(row == null ? null : row.values().iterator().next());
      if (rows.next() != null) {
        throw new DihException("cutoffQuery must return one row");
      }
      return time;
    }
  }

  /**
   * Refreshes the changed keys in batches. A key whose row is no longer returned is deleted, so each
   * key gets exactly one action. All queries use the root's connection, and so one snapshot where
   * the database's isolation level provides it.
   */
  private void deltaByRule(EntityState root, DeltaRules.Rule rule) {
    String name = root.def.name();
    log.info("Entity '{}': delta import with the separate delta rules", name);
    String last = checkpoints.cutoff(name);
    if (last == null) {
      throw new DihException(
          "Entity '" + name + "' has no checkpoint yet. Run a full import with clean=true first.");
    }
    variables.set("dih.since", Checkpoints.minus(last, rule.overlapSeconds()));
    variables.set("dih.cutoff", times.get(name + ".cutoff"));
    Set<Object> keys = new LinkedHashSet<>();
    try (RowSource.Rows rows = root.query(variables.replace(rule.changedKeys()), status)) {
      for (Map<String, Object> row = rows.next(); row != null; row = rows.next()) {
        stopIfCancelled();
        if (row.size() != 1 || row.values().iterator().next() == null) {
          throw new DihException("Entity '" + name + "': changedKeys must return one key per row");
        }
        status.rows.incrementAndGet();
        keys.add(row.values().iterator().next());
        if (keys.size() > rule.maxKeys()) {
          throw new DihException(
              "Entity '" + name + "': more than " + rule.maxKeys()
                  + " rows changed. Run a full import instead.");
        }
      }
    }
    status.changed.addAndGet(keys.size());
    status.markIdentified();

    root.ruleSql = rule.rows().replace("${dih.query}", root.def.attribute("query"));
    root.idColumn = rule.idColumn();
    List<Object> all = limit(keys);
    for (int from = 0; from < all.size(); from += rule.batchSize()) {
      List<Object> batch = all.subList(from, Math.min(all.size(), from + rule.batchSize()));
      variables.set(
          "dih.keys", String.join(",", batch.stream().map(EntityState::literal).toList()));
      Set<String> missing = new LinkedHashSet<>();
      for (Object key : batch) {
        variables.set("dih.key", key);
        missing.add(variables.replace(rule.idTemplate()));
      }
      root.seenIds = new HashSet<>();
      root.restartZippers();
      read(root, null, null, true, true);
      if (!missing.containsAll(root.seenIds)) {
        throw new DihException(
            "Entity '" + name + "': rows returned IDs that idTemplate does not produce. Check"
                + " idTemplate, idColumn and rows.");
      }
      missing.removeAll(root.seenIds);
      for (String id : missing) {
        writer.deleteById(id);
        status.deleted.incrementAndGet();
      }
    }
  }

  // ---- The import itself ----

  /** As in Solr 8, a root without preImportDeleteQuery clears the whole core, once. */
  private void clean(List<EntityState> roots) {
    boolean all = false;
    for (EntityState root : roots) {
      String q = root.def.attribute("preImportDeleteQuery");
      if (q != null) {
        writer.deleteByQuery(variables.replace(q));
      } else if (!all) {
        writer.deleteByQuery("*:*");
        all = true;
      }
    }
    status.markCleaned();
  }

  /** Deletions made by custom code. Solr 8 left them out of its count. */
  void deleteById(String id) {
    writer.deleteById(id);
    changedByCode = true;
  }

  void deleteByQuery(String query) {
    writer.deleteByQuery(query);
    changedByCode = true;
  }

  /**
   * Reads all rows of an entity for one parent row.
   *
   * @param doc the document being built, or null above the entity that produces documents
   * @param top whether this is a direct child of {@code <document>}, where a bad row can be dropped
   *     without ending the import
   * @param delta whether to read the current changed key instead of everything
   */
  private void read(
      EntityState e, RowContext parent, Document doc, boolean top, boolean delta) {
    RowContext context = new RowContext(this, e, parent, process(delta));
    TransformedRows rows = new TransformedRows(e, context, delta);
    // Limits count the rows that make documents. A delta has already limited its keys.
    boolean limited =
        request.limited() && e.def.docRoot() && request.mode() == ImportRequest.Mode.FULL;
    long seen = 0;
    try {
      while (true) {
        stopIfCancelled();
        // Written this way because rows is Long.MAX_VALUE when only start is set.
        if (limited && status.documents() - request.start() > request.rows()) {
          return;
        }
        seen++;
        try {
          Document target = doc;
          if (e.def.docRoot()) {
            target = new Document();
            context.document = target;
            for (var above : ancestors) {
              addFields(above.getKey().def, above.getValue(), target);
            }
          }
          Map<String, Object> row = rows.next();
          if (row == null) {
            return;
          }
          if (limited && seen <= request.start()) {
            continue;
          }
          if (limited && seen - request.start() > request.rows()) {
            return;
          }
          status.rows.incrementAndGet();
          build(e, context, row, target, delta);
        } catch (DihException x) {
          if (x.kind() == Kind.SKIP_ROW) {
            continue;
          }
          if (!top || x.kind() == Kind.ABORT) {
            throw x;
          }
          if (x.kind() == Kind.SKIP_DOCUMENT) {
            status.skipped.incrementAndGet();
          } else {
            status.failed.incrementAndGet();
            log.warn("A row of entity '{}' was dropped", e.def.name(), x);
          }
        }
      }
    } finally {
      rows.close();
      variables.popRow(e.def.name());
    }
  }

  private void build(
      EntityState e, RowContext context, Map<String, Object> row, Document doc, boolean delta) {
    variables.pushRow(e.def.name(), row);
    Document target = doc;
    if (doc != null) {
      if (e.def.nested()) {
        target = new Document();
      }
      specialCommands(row);
      addFields(e.def, row, target);
      if (e.def.nested()) {
        doc.children().add(target);
      }
    }
    ancestors.push(Map.entry(e, row));
    try {
      for (EntityState child : e.children) {
        read(child, context, target, false, delta && child.def.docRoot());
      }
    } finally {
      ancestors.pop();
    }
    if (e.def.docRoot() && !target.fields().isEmpty()) {
      stopIfCancelled();
      status.documents.incrementAndGet();
      writer.add(target, this::rejected);
    }
  }

  /** Solr 8 also carried on after a document that Solr refused. */
  private void rejected(String reason) {
    status.documents.decrementAndGet();
    status.failed.incrementAndGet();
    status.warn("Solr refused a document: " + reason);
    log.warn("Solr refused a document: {}", reason);
  }

  /** Columns such as {@code $skipDoc} are instructions, not data. */
  private void specialCommands(Map<String, Object> row) {
    each(
        row.get("$deleteDocById"),
        id -> {
          writer.deleteById(id);
          status.deleted.incrementAndGet();
        });
    each(
        row.get("$deleteDocByQuery"),
        query -> {
          writer.deleteByQuery(query);
          status.deleted.incrementAndGet();
        });
    if (isTrue(row.get("$skipDoc"))) {
      throw new DihException(Kind.SKIP_DOCUMENT, "Skipped by $skipDoc", null);
    }
    if (isTrue(row.get("$skipRow"))) {
      throw new DihException(Kind.SKIP_ROW, "Skipped by $skipRow", null);
    }
  }

  private static void each(Object value, Consumer<String> action) {
    if (value instanceof Collection<?> c) {
      c.forEach(v -> action.accept(v.toString()));
    } else if (value != null) {
      action.accept(value.toString());
    }
  }

  static boolean isTrue(Object value) {
    return value != null && Boolean.parseBoolean(value.toString());
  }

  private void addFields(EntityDef e, Map<String, Object> row, Document doc) {
    for (Map.Entry<String, Object> cell : row.entrySet()) {
      String column = cell.getKey();
      if (cell.getValue() == null || column.startsWith("$")) {
        continue;
      }
      List<FieldDef> mapped = e.fields().stream().filter(f -> f.column().equals(column)).toList();
      if (mapped.isEmpty()) {
        // An unmapped column is indexed only when the schema has a field for it.
        put(doc, schema.field(column), cell.getValue());
      }
      for (FieldDef f : mapped) {
        put(doc, schema.field(variables.replace(f.name())), cell.getValue());
      }
    }
  }

  /** Lists fill a multi-valued field. A single-valued field keeps the first value it is given. */
  private static void put(Document doc, SchemaView.Field field, Object value) {
    if (field == null) {
      return;
    }
    Collection<?> values = value instanceof Collection<?> c ? c : List.of(value);
    for (Object v : values) {
      if (v == null) {
        continue;
      }
      if (!field.multiValued()) {
        doc.fields().putIfAbsent(field.name(), v);
        return;
      }
      @SuppressWarnings("unchecked")
      List<Object> list =
          (List<Object>) doc.fields().computeIfAbsent(field.name(), k -> new ArrayList<>());
      list.add(v);
    }
  }

  private void closeSources() {
    synchronized (open) {
      states.forEach(EntityState::close);
      states.clear();
      open.forEach(RowSource::close);
      open.clear();
    }
  }

  private void stopIfCancelled() {
    if (cancelled) {
      throw new DihException("Cancelled");
    }
  }

  private String onError(EntityState e) {
    String o = variables.replace(e.def.attribute("onError"));
    return o == null ? "abort" : o;
  }

  private List<Map<String, Object>> transform(
      EntityState entity, RowContext context, String onError, Map<String, Object> first) {
    List<Map<String, Object>> current = List.of(first);
    boolean stop = isTrue(first.get("$stopTransform"));
    for (RowTransformer t : entity.transformers) {
      if (stop) {
        break;
      }
      try {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : current) {
          variables.pushRow(entity.def.name(), row);
          Object result = t.transform(row, context);
          if (result instanceof Map<?, ?> m) {
            stop = isTrue(m.get("$stopTransform"));
            out.add(rowOf(m));
          } else if (result instanceof List<?> l) {
            l.forEach(m -> out.add(rowOf((Map<?, ?>) m)));
          } else if (result != null) {
            throw new DihException("A transformer must return a row or a list of rows");
          }
        }
        current = out;
      } catch (DihException e) {
        // An error that names its own effect keeps it, except under continue.
        if (!"continue".equals(onError)) {
          throw e;
        }
        log.warn("A transformer of entity '{}' failed", entity.def.name(), e);
      } catch (RuntimeException e) {
        if (!"continue".equals(onError)) {
          Kind kind = "skip".equals(onError) ? Kind.SKIP_DOCUMENT : Kind.ABORT;
          throw new DihException(kind, "A transformer failed: " + e, e);
        }
        log.warn("A transformer of entity '{}' failed", entity.def.name(), e);
      }
    }
    return current;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> rowOf(Map<?, ?> m) {
    return (Map<String, Object>) m;
  }

  /** The rows of an entity after its transformers, which may drop or split them. */
  private final class TransformedRows {
    private final EntityState entity;
    private final RowContext context;
    private final String onError;
    private final boolean delta;
    private final Deque<Map<String, Object>> ready = new ArrayDeque<>();
    private RowSource.Rows rows;
    private boolean ended;

    TransformedRows(EntityState entity, RowContext context, boolean delta) {
      this.entity = entity;
      this.context = context;
      this.delta = delta;
      this.onError = onError(entity);
    }

    Map<String, Object> next() {
      while (ready.isEmpty() && !ended) {
        Map<String, Object> row;
        try {
          if (rows == null) {
            rows = entity.open(variables, status, delta);
          }
          row = rows.next();
        } catch (RuntimeException e) {
          ended = true;
          // A delta rule deletes what it does not see, so it must never see only a part.
          if (cancelled || "abort".equals(onError) || entity.seenIds != null) {
            throw e;
          }
          // As in Solr 8, a query that fails under skip or continue counts as having no more rows.
          status.warn("Entity '" + entity.def.name() + "' stopped early: " + e.getMessage());
          log.warn("Entity '{}' stopped early", entity.def.name(), e);
          return null;
        }
        if (row == null) {
          ended = true;
        } else {
          if (entity.seenIds != null) {
            entity.seenIds.add(String.valueOf(row.get(entity.idColumn)));
          }
          ready.addAll(transform(entity, context, onError, row));
        }
      }
      return ready.poll();
    }

    void close() {
      if (rows != null) {
        rows.close();
      }
    }
  }
}
