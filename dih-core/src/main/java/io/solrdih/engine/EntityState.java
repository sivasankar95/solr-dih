package io.solrdih.engine;

import io.solrdih.DihException;
import io.solrdih.config.DihConfig.EntityDef;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** One entity during one import: its connection, its transformers and any rows it keeps. */
final class EntityState {
  final EntityDef def;
  final RowSource source;
  final List<RowTransformer> transformers;
  final List<Map<String, String>> fieldAttributes;
  final List<EntityState> children = new ArrayList<>();

  private static final Pattern WHERE = Pattern.compile("(?is)^\\s*select\\b.*\\bwhere\\b");

  /** Set by a delta rule. */
  String ruleSql;

  /** While not null, collects the IDs of the rows that the database returns. */
  Set<String> seenIds;

  String idColumn;
  private final String keyColumn;
  private final String lookup;
  private final boolean cached;
  private final boolean zipper;
  private final Map<String, Cache> caches = new HashMap<>();
  private RowSource.Rows ordered;
  private Map<String, Object> waiting;
  private Object lastParent;
  private Object lastChild;

  EntityState(
      EntityDef def,
      RowSource source,
      List<RowTransformer> transformers,
      List<Map<String, String>> fieldAttributes) {
    this.def = def;
    this.source = source;
    this.transformers = transformers;
    this.fieldAttributes = fieldAttributes;
    String where = def.attribute("where");
    String key = def.attribute("cacheKey");
    if (where != null) {
      String[] sides = where.split("=");
      if (sides.length != 2) {
        throw new DihException("Entity '" + def.name() + "': where must be column=entity.column");
      }
      keyColumn = sides[0].trim();
      lookup = sides[1].trim();
    } else {
      keyColumn = key;
      lookup = def.attribute("cacheLookup");
    }
    if (keyColumn != null && lookup == null) {
      throw new DihException("Entity '" + def.name() + "' has a cacheKey but no cacheLookup");
    }
    zipper = "zipper".equals(def.attribute("join")) && keyColumn != null;
    String processor = def.attributes().getOrDefault("processor", "");
    cached = !zipper
        && (def.attribute("cacheImpl") != null || processor.endsWith("CachedSqlEntityProcessor"));
  }

  /** The SQL that reads one changed row, or, with a delta rule, one batch of them. */
  String deltaSql(Variables variables) {
    if (ruleSql != null) {
      return ruleSql;
    }
    String own = def.attribute("deltaImportQuery");
    if (own != null) {
      return own;
    }
    // Solr 8 added a condition on the key to the full query.
    String pk = def.attribute("pk");
    if (pk == null) {
      throw new DihException("Entity '" + def.name() + "' needs a pk for delta imports");
    }
    StringBuilder sql = new StringBuilder(def.attribute("query"));
    String glue = WHERE.matcher(sql).find() ? " and " : " where ";
    for (String column : pk.split(",")) {
      column = column.trim();
      Object value = variables.lookup("dataimporter.delta." + column);
      if (value == null) {
        value = variables.lookup(
            "dataimporter.delta." + column.substring(column.lastIndexOf('.') + 1));
      }
      if (value == null) {
        throw new DihException(
            "Entity '" + def.name() + "': the delta query does not return its pk " + column);
      }
      sql.append(glue).append(column).append(" = ").append(literal(value));
      glue = " and ";
    }
    return sql.toString();
  }

  /** Writes a key into SQL. Odd characters are refused, because databases escape differently. */
  static String literal(Object key) {
    if (key instanceof Number) {
      return key.toString();
    }
    String text = key.toString();
    if (text.contains("'") || text.contains("\\")) {
      throw new DihException("The key " + text + " contains a quote or backslash");
    }
    return "'" + text + "'";
  }

  /** Forgets how far an ordered join has read, before the root is queried again. */
  void restartZippers() {
    if (ordered != null) {
      ordered.close();
      ordered = null;
    }
    waiting = null;
    lastParent = null;
    lastChild = null;
    children.forEach(EntityState::restartZippers);
  }

  /** Rows for the current parent row. */
  RowSource.Rows open(Variables variables, ImportStatus status, boolean delta) {
    if (def.readsLines()) {
      return lines(variables, status);
    }
    String sql = variables.replace(delta ? deltaSql(variables) : def.attribute("query"));
    if (zipper) {
      return zip(sql, variables.lookup(lookup), status);
    }
    if (!cached) {
      return query(sql, status);
    }
    Cache cache = caches.get(sql);
    if (cache == null) {
      cache = new Cache();
      try (RowSource.Rows rows = query(sql, status)) {
        for (Map<String, Object> r = rows.next(); r != null; r = rows.next()) {
          cache.add(r, keyColumn);
        }
      }
      caches.put(sql, cache);
    }
    List<Map<String, Object>> found =
        keyColumn == null ? cache.all : cache.find(variables.lookup(lookup), def.name());
    Iterator<Map<String, Object>> i = found.iterator();
    return new RowSource.Rows() {
      @Override
      public Map<String, Object> next() {
        // A copy, so a transformer cannot change what the next parent sees.
        return i.hasNext() ? new HashMap<>(i.next()) : null;
      }

      @Override
      public void close() {}
    };
  }

  /** The lines of a file, without those that the entity's two optional patterns leave out. */
  private RowSource.Rows lines(Variables variables, ImportStatus status) {
    Pattern accept = pattern("acceptLineRegex", variables);
    Pattern skip = pattern("skipLineRegex", variables);
    // Solr 8 did not count reading a file as a request to a data source.
    RowSource.Rows rows = source.query(variables.replace(def.attribute("url")));
    return new RowSource.Rows() {
      @Override
      public Map<String, Object> next() {
        for (Map<String, Object> row = rows.next(); row != null; row = rows.next()) {
          String line = (String) row.get("rawLine");
          if ((accept == null || accept.matcher(line).find())
              && (skip == null || !skip.matcher(line).find())) {
            return row;
          }
        }
        return null;
      }

      @Override
      public void close() {
        rows.close();
      }
    };
  }

  private Pattern pattern(String attribute, Variables variables) {
    String text = def.attribute(attribute);
    return text == null ? null : Pattern.compile(variables.replace(text));
  }

  RowSource.Rows query(String sql, ImportStatus status) {
    status.queries.incrementAndGet();
    return source.query(sql);
  }

  /** Walks one ordered result alongside its ordered parent, reading each row once. */
  private RowSource.Rows zip(String sql, Object parent, ImportStatus status) {
    if (parent == null) {
      throw new DihException("Entity '" + def.name() + "': " + lookup + " has no value");
    }
    if (lastParent != null && compare(lastParent, parent) >= 0) {
      throw new DihException(
          "Entity '" + def.name() + "': parent rows are not in strictly increasing order");
    }
    lastParent = parent;
    if (ordered == null) {
      ordered = query(sql, status);
      waiting = ordered.next();
    }
    return new RowSource.Rows() {
      @Override
      public Map<String, Object> next() {
        while (waiting != null) {
          Object child = waiting.get(keyColumn);
          if (child == null || (lastChild != null && compare(lastChild, child) > 0)) {
            throw new DihException(
                "Entity '" + def.name() + "': rows are not in increasing " + keyColumn + " order");
          }
          lastChild = child;
          int c = compare(child, parent);
          if (c > 0) {
            return null;
          }
          Map<String, Object> row = waiting;
          waiting = ordered.next();
          if (c == 0) {
            return row;
          }
        }
        return null;
      }

      @Override
      public void close() {}
    };
  }

  @SuppressWarnings("unchecked")
  private int compare(Object a, Object b) {
    try {
      return ((Comparable<Object>) a).compareTo(b);
    } catch (ClassCastException e) {
      throw differentTypes(def.name(), a, b, e);
    }
  }

  private static DihException differentTypes(String name, Object a, Object b, Exception e) {
    return new DihException(
        "Entity '" + name + "' compares a " + a.getClass().getSimpleName() + " key with a "
            + b.getClass().getSimpleName() + ". Cast one of them in the SQL.", e);
  }

  void close() {
    if (ordered != null) {
      ordered.close();
      ordered = null;
    }
    caches.clear();
  }

  /** All rows of one query, held in memory. */
  private static final class Cache {
    final List<Map<String, Object>> all = new ArrayList<>();
    final TreeMap<Object, List<Map<String, Object>>> byKey = new TreeMap<>();

    void add(Map<String, Object> row, String keyColumn) {
      if (keyColumn == null) {
        all.add(row);
        return;
      }
      Object key = row.get(keyColumn);
      if (key != null) {
        byKey.computeIfAbsent(key, k -> new ArrayList<>()).add(row);
      }
    }

    List<Map<String, Object>> find(Object key, String entity) {
      if (key == null) {
        return List.of();
      }
      Collection<?> keys = key instanceof Collection<?> c ? c : List.of(key);
      List<Map<String, Object>> out = new ArrayList<>();
      for (Object k : keys) {
        try {
          out.addAll(byKey.getOrDefault(k, List.of()));
        } catch (ClassCastException e) {
          throw differentTypes(entity, byKey.firstKey(), k, e);
        }
      }
      return out;
    }
  }
}
