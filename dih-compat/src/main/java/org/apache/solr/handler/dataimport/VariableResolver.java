package org.apache.solr.handler.dataimport;

import io.solrdih.engine.Variables;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The Solr 8.11 view of the engine's variables. */
public class VariableResolver {
  private final Variables variables;

  public VariableResolver(Variables variables) {
    this.variables = variables;
  }

  /** Returns an empty string for an unknown name, as Solr 8 did. */
  public Object resolve(String name) {
    Object v = name == null ? null : variables.lookup(name);
    return v == null ? "" : v;
  }

  public String replaceTokens(String template) {
    return variables.replace(template);
  }

  public List<String> getVariables(String expr) {
    return new ArrayList<>(Variables.namesIn(expr));
  }

  public void addNamespace(String name, Map<String, Object> newMap) {
    if (newMap == null) {
      return;
    }
    if (name != null && !name.contains(".")) {
      variables.pushRow(name, newMap);
    } else {
      newMap.forEach((k, v) -> variables.set(name == null ? k : name + "." + k, v));
    }
  }

  public void removeNamespace(String name) {
    variables.popRow(name);
  }
}
