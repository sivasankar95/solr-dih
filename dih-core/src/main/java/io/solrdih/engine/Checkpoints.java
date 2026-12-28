package io.solrdih.engine;

import io.solrdih.DihException;
import io.solrdih.config.DihConfig;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Remembers how far each entity has been indexed.
 *
 * <p>In strict mode a time is saved only when a commit covers everything up to it, so an interrupted
 * import is repeated. Legacy mode saves whenever Solr 8 did.
 */
public final class Checkpoints {
  static final DateTimeFormatter TIME =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
  private static final String LAST = "last_index_time";
  private static final String REBUILD = "_rebuild.";
  private static final String RUN = "_run.";

  /** A run that was active when the process stopped. */
  public record Interrupted(String id, String command, String started) {}

  private final StateStore store;
  private final boolean legacy;

  public Checkpoints(StateStore store, boolean legacy) {
    this.store = store;
    this.legacy = legacy;
  }

  /** A copy for a preview. What happens to it is not saved. */
  public Checkpoints copy() {
    Map<String, String> state = new TreeMap<>(store.load());
    return new Checkpoints(
        new StateStore() {
          @Override
          public Map<String, String> load() {
            return new TreeMap<>(state);
          }

          @Override
          public void save(Map<String, String> next) {
            state.clear();
            state.putAll(next);
          }
        },
        legacy);
  }

  public boolean legacy() {
    return legacy;
  }

  /** The saved times by entity, for display. */
  public Map<String, String> times() {
    Map<String, String> out = new TreeMap<>();
    store.load().forEach((k, v) -> {
      if (!k.startsWith("_")) {
        out.put(k, v);
      }
    });
    return out;
  }

  /** Entities whose documents were deleted by a clean step that never finished. */
  public List<String> needRebuild() {
    return store.load().keySet().stream()
        .filter(k -> k.startsWith(REBUILD))
        .map(k -> k.substring(REBUILD.length()))
        .toList();
  }

  /** The run that never ended, or null. Only meaningful while no run is active. */
  public Interrupted interrupted() {
    Map<String, String> s = store.load();
    String id = s.get(RUN + "id");
    return id == null ? null : new Interrupted(id, s.get(RUN + "command"), s.get(RUN + "started"));
  }

  void begin(String id, String command) {
    Map<String, String> s = store.load();
    s.put(RUN + "id", id);
    s.put(RUN + "command", command);
    s.put(RUN + "started", Instant.now().toString());
    store.save(s);
  }

  void end() {
    Map<String, String> s = store.load();
    s.keySet().removeIf(k -> k.startsWith(RUN));
    store.save(s);
  }

  /** Must be saved before anything is deleted. */
  void markRebuild(Collection<String> entities) {
    Map<String, String> s = store.load();
    entities.forEach(e -> s.put(REBUILD + e, Instant.now().toString()));
    store.save(s);
  }

  /**
   * Ends a successful run in one write.
   *
   * @param times new times by entity, or empty to keep the old ones
   * @param rebuilt entities that were completely rebuilt
   */
  void succeed(Map<String, String> times, Collection<String> rebuilt) {
    Map<String, String> s = store.load();
    s.putAll(times);
    rebuilt.forEach(e -> s.remove(REBUILD + e));
    s.keySet().removeIf(k -> k.startsWith(RUN));
    store.save(s);
  }

  /** The last database cutoff of an entity that has a delta rule, or null. */
  String cutoff(String entity) {
    return store.load().get(entity + ".cutoff");
  }

  static String minus(String time, long seconds) {
    return TIME.format(LocalDateTime.parse(time, TIME).minusSeconds(seconds));
  }

  static String requireTime(Object value) {
    String text = String.valueOf(value);
    try {
      LocalDateTime.parse(text, TIME);
      return text;
    } catch (DateTimeParseException e) {
      throw new DihException(
          "cutoffQuery must return text like 2026-01-31 23:59:59, but returned " + text, e);
    }
  }

  /** Sets the time variables that the XML's own queries use, as Solr 8 did. */
  void setVariables(Variables v, DihConfig config, Date start) {
    Map<String, String> saved = store.load();
    String epoch = format(config, new Date(0));
    for (String prefix : List.of("dataimporter.", "dih.")) {
      v.set(prefix + LAST, saved.getOrDefault(LAST, epoch));
      v.set(prefix + "index_start_time", start);
      config.entities().forEach(e ->
          v.set(
              prefix + e.name() + "." + LAST,
              saved.getOrDefault(e.name() + "." + LAST, epoch)));
    }
  }

  /** Solr 8 wrote these times in the time zone of its own process. */
  static String format(DihConfig config, Date time) {
    Map<String, String> writer = config.propertyWriter();
    String tag = writer.get("locale");
    return new SimpleDateFormat(
            writer.getOrDefault("dateFormat", "yyyy-MM-dd HH:mm:ss"),
            tag == null ? Locale.ROOT : Locale.forLanguageTag(tag.replace('_', '-')))
        .format(time);
  }
}
