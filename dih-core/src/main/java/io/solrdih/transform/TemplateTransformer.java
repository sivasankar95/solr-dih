package io.solrdih.transform;

import io.solrdih.engine.RowContext;
import io.solrdih.engine.RowTransformer;
import io.solrdih.engine.Variables;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Fills a column from its {@code template}. A lone {@code ${variable}} keeps its original type. */
final class TemplateTransformer implements RowTransformer {
  @Override
  public Object transform(Map<String, Object> row, RowContext context) {
    Variables variables = context.variables();
    for (Map<String, String> field : context.fields()) {
      String template = field.get("template");
      if (template == null) {
        continue;
      }
      Set<String> names = Variables.namesIn(template);
      Object value;
      if (names.size() == 1 && template.equals("${" + names.iterator().next() + "}")) {
        value = variables.lookup(names.iterator().next());
        value = value == null ? "" : value;
      } else {
        value = variables.replace(template);
      }
      // Solr 8 appends to a value the query already returned instead of replacing it.
      String column = field.get("column");
      Object previous = row.get(column);
      if (previous == null) {
        row.put(column, value);
      } else {
        List<Object> all = new ArrayList<>();
        if (previous instanceof List<?> l) {
          all.addAll(l);
        } else {
          all.add(previous);
        }
        all.add(value);
        row.put(column, all);
      }
    }
    return row;
  }
}
