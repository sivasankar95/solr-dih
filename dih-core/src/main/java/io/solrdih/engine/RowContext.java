package io.solrdih.engine;

import io.solrdih.config.DihConfig;
import io.solrdih.config.DihConfig.EntityDef;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** What a transformer or listener can see of the running import. */
public final class RowContext {
  /** The names Solr 8 gave to the phases of an import. */
  public enum Process {
    FULL_DUMP,
    DELTA_DUMP,
    FIND_DELTA
  }

  private final Process process;
  private final ImportRun run;
  private final EntityState entity;
  private final RowContext parent;
  private final Map<String, Object> session = new HashMap<>();
  Document document;

  RowContext(ImportRun run, EntityState entity, RowContext parent, Process process) {
    this.process = process;
    this.run = run;
    this.entity = entity;
    this.parent = parent;
  }

  /** The entity being read, or null in an event listener. */
  public EntityDef entity() {
    return entity == null ? null : entity.def;
  }

  /** Attributes of the entity's fields, completed from the schema. */
  public List<Map<String, String>> fields() {
    return entity == null ? List.of() : entity.fieldAttributes;
  }

  public Process process() {
    return process;
  }

  public RowContext parent() {
    return parent;
  }

  public Variables variables() {
    return run.variables;
  }

  public DihConfig config() {
    return run.config;
  }

  public Map<String, Object> requestParameters() {
    return run.request.parameters();
  }

  public ImportStatus status() {
    return run.status();
  }

  public void deleteById(String id) {
    run.deleteById(id);
  }

  public void deleteByQuery(String query) {
    run.deleteByQuery(query);
  }

  /** Opens a data source by name, or the entity's own when null. It closes with the import. */
  public RowSource openSource(String name) {
    return run.openExtraSource(name == null && entity != null ? entity.def : null, name);
  }

  /** Values that live as long as this entity is read for one parent row. */
  public Map<String, Object> entitySession() {
    return session;
  }

  public Map<String, Object> importSession() {
    return run.session;
  }

  public Map<String, Object> coreSession() {
    return run.coreSession;
  }

  /** Values that live as long as the current document, or null outside one. */
  public Map<String, Object> documentSession() {
    for (RowContext c = this; c != null; c = c.parent) {
      if (c.document != null) {
        return c.document.session;
      }
    }
    return null;
  }
}
