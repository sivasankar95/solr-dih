package io.solrdih.config;

import io.solrdih.DihException;
import io.solrdih.config.DihConfig.EntityDef;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.w3c.dom.Element;

/**
 * SQL kept outside the DIH XML. For each entity it holds either replacements for the XML's own delta
 * queries, or a rule that finds changed keys and re-reads those rows.
 */
public final class DeltaRules {
  public static final DeltaRules NONE = new DeltaRules(Map.of(), Map.of());

  /**
   * Finds and refreshes changed root rows.
   *
   * @param cutoffQuery returns the database's current time as {@code yyyy-MM-dd HH:mm:ss} text
   * @param changedKeys returns one key per affected root row, between {@code ${dih.since}} and
   *     {@code ${dih.cutoff}}
   * @param rows re-reads the rows of {@code ${dih.keys}}; {@code ${dih.query}} is the XML's query
   * @param idColumn the column of those rows that holds the document ID
   * @param idTemplate the document ID for {@code ${dih.key}}, used to delete rows that are gone
   * @param overlapSeconds how far before the last cutoff to look again
   */
  public record Rule(
      String cutoffQuery,
      String changedKeys,
      String rows,
      String idColumn,
      String idTemplate,
      long overlapSeconds,
      int batchSize,
      int maxKeys) {}

  private static final Set<String> OVERRIDES =
      Set.of("deltaQuery", "deltaImportQuery", "deletedPkQuery", "parentDeltaQuery");
  private static final Set<String> RULE_SQL = Set.of("cutoffQuery", "changedKeys", "rows");
  private static final Set<String> ATTRIBUTES =
      Set.of("name", "idColumn", "idTemplate", "overlapSeconds", "batchSize", "maxKeys");

  private final Map<String, Rule> rules;
  private final Map<String, Map<String, String>> overrides;

  private DeltaRules(Map<String, Rule> rules, Map<String, Map<String, String>> overrides) {
    this.rules = rules;
    this.overrides = overrides;
  }

  /** Returns the rule for a root entity, or null if the XML's own delta queries apply. */
  public Rule rule(String entity) {
    return rules.get(entity);
  }

  public static DeltaRules parse(InputStream in) {
    Element root = Xml.read(in, "delta rules");
    if (!"deltaRules".equals(root.getTagName()) || !"1".equals(root.getAttribute("version"))) {
      throw new DihException("The delta rules must start with <deltaRules version=\"1\">");
    }
    Map<String, Rule> rules = new HashMap<>();
    Map<String, Map<String, String>> overrides = new HashMap<>();
    for (Element e : Xml.children(root)) {
      Map<String, String> a = Xml.attributes(e);
      String name = a.get("name");
      if (!"entity".equals(e.getTagName()) || name == null) {
        throw new DihException("The delta rules may only contain <entity name=\"...\">");
      }
      String where = "Delta rules for '" + name + "': ";
      if (!ATTRIBUTES.containsAll(a.keySet())) {
        throw new DihException(where + "unknown attribute in " + a.keySet());
      }
      Map<String, String> sql = new LinkedHashMap<>();
      for (Element c : Xml.children(e)) {
        if (!OVERRIDES.contains(c.getTagName()) && !RULE_SQL.contains(c.getTagName())) {
          throw new DihException(where + "unknown element <" + c.getTagName() + ">");
        }
        sql.put(c.getTagName(), c.getTextContent().trim());
      }
      if (sql.containsKey("changedKeys")) {
        if (!sql.keySet().equals(RULE_SQL) || a.get("idTemplate") == null
            || a.get("idColumn") == null) {
          throw new DihException(
              where + "changedKeys needs cutoffQuery, rows, idColumn and idTemplate, and replaces"
                  + " the other delta queries");
        }
        if (!sql.get("rows").contains("${dih.keys}")
            || !a.get("idTemplate").contains("${dih.key}")) {
          throw new DihException(where + "rows must use ${dih.keys} and idTemplate ${dih.key}");
        }
        rules.put(
            name,
            new Rule(
                sql.get("cutoffQuery"), sql.get("changedKeys"), sql.get("rows"),
                a.get("idColumn"), a.get("idTemplate"),
                number(a, "overlapSeconds", 120, 0, where),
                number(a, "batchSize", 500, 1, where),
                number(a, "maxKeys", 500_000, 1, where)));
      } else if (sql.isEmpty() || !OVERRIDES.containsAll(sql.keySet())) {
        throw new DihException(where + "needs changedKeys or at least one replaced query");
      } else {
        overrides.put(name, sql);
      }
    }
    return new DeltaRules(rules, overrides);
  }

  private static int number(Map<String, String> a, String key, int normal, int min, String where) {
    try {
      int n = a.containsKey(key) ? Integer.parseInt(a.get(key)) : normal;
      if (n >= min) {
        return n;
      }
    } catch (NumberFormatException e) {
      // Reported below.
    }
    throw new DihException(where + key + " must be a whole number of at least " + min);
  }

  /** Puts the replaced queries into the configuration. Fails on names the XML does not have. */
  public DihConfig apply(DihConfig config) {
    Set<String> unused = new HashSet<>(overrides.keySet());
    List<EntityDef> entities = config.entities().stream().map(e -> apply(e, unused)).toList();
    unused.addAll(rules.keySet());
    config.entities().forEach(e -> unused.remove(e.name()));
    if (!unused.isEmpty()) {
      throw new DihException(
          "The delta rules name entities that the XML does not have at that level: " + unused);
    }
    for (EntityDef e : config.entities()) {
      if (rules.containsKey(e.name()) && !e.docRoot()) {
        throw new DihException("changedKeys cannot be used on '" + e.name()
            + "', because it has rootEntity=\"false\"");
      }
    }
    return new DihConfig(
        config.dataSources(), entities, config.documentAttributes(), config.script(),
        config.functions(), config.propertyWriter(), config.unsupported());
  }

  private EntityDef apply(EntityDef e, Set<String> unused) {
    unused.remove(e.name());
    Map<String, String> attributes = new LinkedHashMap<>(e.attributes());
    attributes.putAll(overrides.getOrDefault(e.name(), Map.of()));
    List<EntityDef> children = new ArrayList<>();
    e.children().forEach(c -> children.add(apply(c, unused)));
    return new EntityDef(
        e.name(), attributes, e.fields(), List.copyOf(children), e.docRoot(), e.nested());
  }
}
