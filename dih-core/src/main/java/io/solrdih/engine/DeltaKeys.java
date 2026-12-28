package io.solrdih.engine;

import io.solrdih.DihException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Finds changed root rows with the XML's own {@code deltaQuery}, {@code parentDeltaQuery} and {@code
 * deletedPkQuery}, in Solr 8's order: children first, each reporting which parent rows it affects.
 */
final class DeltaKeys {
  private final ImportRun run;
  /** Rows whose documents must go. */
  final Set<Map<String, Object>> deleted = new LinkedHashSet<>();

  DeltaKeys(ImportRun run) {
    this.run = run;
  }

  /** Returns the changed key rows of a root entity, without the deleted ones. */
  Set<Map<String, Object>> collect(EntityState root) {
    Set<Map<String, Object>> changed = find(root, null);
    changed.removeAll(deleted);
    return changed;
  }

  private Set<Map<String, Object>> find(EntityState e, EntityState parent) {
    Set<Map<String, Object>> affected = new LinkedHashSet<>();
    for (EntityState child : e.children) {
      affected.addAll(find(child, e));
    }
    Map<String, Map<String, Object>> changed = new LinkedHashMap<>();
    run.eachRow(e, "deltaQuery", true, row -> changed.put(key(e, row).toString(), row));
    Set<Map<String, Object>> gone = new LinkedHashSet<>();
    run.eachRow(e, "deletedPkQuery", true, row -> {
      gone.add(row);
      changed.remove(key(e, row).toString());
    });
    affected.addAll(changed.values());
    if (e.def.docRoot()) {
      deleted.addAll(gone);
    }
    if (parent == null) {
      return affected;
    }
    Set<Map<String, Object>> parents = new LinkedHashSet<>();
    Set<Map<String, Object>> sources = new LinkedHashSet<>(affected);
    sources.addAll(gone);
    for (Map<String, Object> row : sources) {
      run.variables.pushRow(e.def.name(), row);
      try {
        run.eachRow(e, "parentDeltaQuery", false, p -> parents.add(new HashMap<>(p)));
      } finally {
        run.variables.popRow(e.def.name());
      }
    }
    return parents;
  }

  /** The value of the entity's {@code pk}. A column may add or lack a table prefix. */
  static Object key(EntityState e, Map<String, Object> row) {
    String pk = e.def.attribute("pk");
    if (pk == null) {
      throw new DihException("Entity '" + e.def.name() + "' needs a pk for delta imports");
    }
    if (row.containsKey(pk)) {
      if (row.get(pk) == null) {
        throw new DihException("Entity '" + e.def.name() + "': a changed row has no " + pk);
      }
      return row.get(pk);
    }
    Object found = null;
    for (Map.Entry<String, Object> c : row.entrySet()) {
      if (c.getKey().endsWith("." + pk) || pk.endsWith("." + c.getKey())) {
        if (found != null) {
          throw new DihException(
              "Entity '" + e.def.name() + "': several columns could be its pk " + pk);
        }
        found = c.getValue();
      }
    }
    if (found == null) {
      throw new DihException(
          "Entity '" + e.def.name() + "': the delta query does not return its pk " + pk);
    }
    return found;
  }
}
