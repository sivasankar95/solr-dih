package io.solrdih.engine;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves {@code ${name}} placeholders. Rows of the enclosing entities win over deployment
 * settings. As in Solr 8, an unknown variable becomes an empty string.
 */
public final class Variables {
  private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{(.*?)}");
  private static final Pattern FUNCTION =
      Pattern.compile("(?:dataimporter|dih)\\.functions\\.(\\w+)\\((.*)\\)", Pattern.DOTALL);

  private static final List<String> DELTA = List.of("dataimporter.delta.", "dih.delta.");

  private final Function<String, String> settings;
  private final Map<String, Object> fixed = new HashMap<>();
  private final Map<String, Map<String, Object>> rows = new HashMap<>();
  private Map<String, Object> delta = Map.of();
  private final Map<String, Extensions.Evaluator> functions = new HashMap<>(Functions.BUILT_IN);

  /** @param settings looks up deployment values such as {@code solr.db.user}; returns null if unset */
  public Variables(Function<String, String> settings) {
    this.settings = settings;
  }

  public void set(String name, Object value) {
    fixed.put(name, value);
  }

  /** Makes the columns of a row available as {@code ${entity.column}}. */
  public void pushRow(String entity, Map<String, Object> row) {
    rows.put(entity, row);
  }

  public void popRow(String entity) {
    rows.remove(entity);
  }

  /** Makes a changed key available as {@code ${dataimporter.delta.column}}. */
  void setDelta(Map<String, Object> key) {
    delta = key;
  }

  void addFunction(String name, Extensions.Evaluator function) {
    functions.put(name, function);
  }

  /** Returns the value with its type intact, or null when nothing defines it. */
  public Object lookup(String name) {
    int dot = name.indexOf('.');
    if (dot > 0) {
      Map<String, Object> row = rows.get(name.substring(0, dot));
      if (row != null) {
        return row.get(name.substring(dot + 1));
      }
    }
    for (String prefix : DELTA) {
      if (name.startsWith(prefix)) {
        return delta.get(name.substring(prefix.length()));
      }
    }
    Object v = fixed.get(name);
    if (v != null) {
      return v;
    }
    Matcher m = FUNCTION.matcher(name);
    if (m.matches() && functions.containsKey(m.group(1))) {
      return functions.get(m.group(1)).evaluate(m.group(2), this);
    }
    return settings.apply(name);
  }

  public String replace(String text) {
    if (text == null || !text.contains("${")) {
      return text;
    }
    Matcher m = PLACEHOLDER.matcher(text);
    StringBuilder out = new StringBuilder();
    while (m.find()) {
      Object v = lookup(m.group(1));
      m.appendReplacement(out, Matcher.quoteReplacement(v == null ? "" : v.toString()));
    }
    return m.appendTail(out).toString();
  }

  public static Set<String> namesIn(String text) {
    Set<String> out = new LinkedHashSet<>();
    if (text != null) {
      Matcher m = PLACEHOLDER.matcher(text);
      while (m.find()) {
        out.add(m.group(1));
      }
    }
    return out;
  }
}
