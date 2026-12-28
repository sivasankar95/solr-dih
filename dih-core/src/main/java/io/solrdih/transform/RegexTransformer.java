package io.solrdih.transform;

import io.solrdih.engine.RowContext;
import io.solrdih.engine.RowTransformer;
import io.solrdih.engine.Variables;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Splits, replaces or extracts text with {@code splitBy}, {@code replaceWith} and {@code regex}. */
final class RegexTransformer implements RowTransformer {
  private final Map<String, Pattern> patterns = new HashMap<>();

  @Override
  public Object transform(Map<String, Object> row, RowContext context) {
    Variables v = context.variables();
    for (Map<String, String> field : context.fields()) {
      String regex = v.replace(field.get("regex"));
      String splitBy = v.replace(field.get("splitBy"));
      Object source = Transformers.source(row, field);
      if ((regex == null && splitBy == null) || source == null) {
        continue;
      }
      String column = field.get("column");
      String replaceWith = v.replace(field.get("replaceWith"));
      String groupNames = v.replace(field.get("groupNames"));
      if (!(source instanceof List<?> inputs)) {
        // No match leaves the row as it was.
        row.putAll(apply(column, regex, splitBy, replaceWith, groupNames, source.toString()));
        continue;
      }
      Map<String, Object> all = new LinkedHashMap<>();
      all.put(column, new ArrayList<>());
      for (Object input : inputs) {
        apply(column, regex, splitBy, replaceWith, groupNames, input.toString())
            .forEach(
                (name, value) -> {
                  @SuppressWarnings("unchecked")
                  List<Object> list =
                      (List<Object>) all.computeIfAbsent(name, k -> new ArrayList<>());
                  if (value instanceof Collection<?> c) {
                    list.addAll(c);
                  } else {
                    list.add(value);
                  }
                });
      }
      row.putAll(all);
    }
    return row;
  }

  /** Returns the columns to set, which is empty when an extracting regex does not match. */
  private Map<String, Object> apply(
      String column, String regex, String splitBy, String replaceWith, String names, String text) {
    if (splitBy != null) {
      return Map.of(column, new ArrayList<>(Arrays.asList(text.split(splitBy))));
    }
    Matcher m = patterns.computeIfAbsent(regex, Pattern::compile).matcher(text);
    if (replaceWith != null) {
      return Map.of(column, m.replaceAll(replaceWith));
    }
    if (!m.find() || m.groupCount() == 0) {
      return Map.of();
    }
    Map<String, Object> out = new HashMap<>();
    if (m.groupCount() == 1) {
      out.put(column, m.group(1));
    } else if (names == null || names.isBlank()) {
      List<String> groups = new ArrayList<>();
      for (int i = 1; i <= m.groupCount(); i++) {
        groups.add(m.group(i));
      }
      out.put(column, groups);
    } else {
      String[] name = names.split(",");
      for (int i = 1; i <= Math.min(m.groupCount(), name.length); i++) {
        if (!name[i - 1].isBlank()) {
          out.put(name[i - 1], m.group(i));
        }
      }
    }
    return out;
  }
}
