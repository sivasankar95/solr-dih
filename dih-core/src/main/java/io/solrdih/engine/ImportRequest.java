package io.solrdih.engine;

import io.solrdih.DihException;
import java.util.Map;
import java.util.Set;

/**
 * Options of an import.
 *
 * @param entities root entities to run; empty means all
 * @param parameters request parameters, available in the XML as {@code ${dataimporter.request.x}}
 * @param start how many root rows to pass over first
 * @param rows how many root rows to import after that
 */
public record ImportRequest(
    Mode mode,
    boolean clean,
    boolean commit,
    boolean optimize,
    Set<String> entities,
    Map<String, Object> parameters,
    long start,
    long rows) {
  public ImportRequest {
    if (start < 0 || rows < 0) {
      throw new DihException("start and rows cannot be negative");
    }
  }

  /** A request without limits. */
  public ImportRequest(
      Mode mode,
      boolean clean,
      boolean commit,
      boolean optimize,
      Set<String> entities,
      Map<String, Object> parameters) {
    this(mode, clean, commit, optimize, entities, parameters, 0, Long.MAX_VALUE);
  }

  /** Whether some rows are left out on purpose. */
  public boolean limited() {
    return start > 0 || rows < Long.MAX_VALUE;
  }

  public enum Mode {
    FULL("full-import"),
    DELTA("delta-import");

    private final String command;

    Mode(String command) {
      this.command = command;
    }

    public String command() {
      return command;
    }
  }

  /** Solr 8's defaults for {@code command=full-import}. */
  public static ImportRequest fullImport() {
    return new ImportRequest(Mode.FULL, true, true, false, Set.of(), Map.of());
  }

  /** Solr 8's defaults for {@code command=delta-import}. */
  public static ImportRequest deltaImport() {
    return new ImportRequest(Mode.DELTA, false, true, false, Set.of(), Map.of());
  }
}
