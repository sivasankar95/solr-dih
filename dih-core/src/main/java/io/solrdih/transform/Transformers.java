package io.solrdih.transform;

import io.solrdih.engine.RowTransformer;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** The transformers that need nothing but the JDK, by their Solr 8 names. */
public final class Transformers {
  private static final String SOLR8_PACKAGE = "org.apache.solr.handler.dataimport.";
  private static final Map<String, Supplier<RowTransformer>> BUILT_IN =
      Map.of(
          "TemplateTransformer", TemplateTransformer::new,
          "DateFormatTransformer", DateFormatTransformer::new,
          "RegexTransformer", RegexTransformer::new,
          "NumberFormatTransformer", NumberFormatTransformer::new,
          "ClobTransformer", ClobTransformer::new,
          "LogTransformer", LogTransformer::new);

  private Transformers() {}

  /** Splits a {@code transformer} attribute, keeping its order. */
  public static List<String> names(String attribute) {
    if (attribute == null || attribute.isBlank()) {
      return List.of();
    }
    return Arrays.stream(attribute.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
  }

  /** Returns a new built-in transformer, or null if the name is not one. */
  public static RowTransformer builtIn(String name) {
    Supplier<RowTransformer> s = BUILT_IN.get(
        name.startsWith(SOLR8_PACKAGE) ? name.substring(SOLR8_PACKAGE.length()) : name);
    return s == null ? null : s.get();
  }

  /** The column a field reads from, which {@code sourceColName} can change. */
  static Object source(Map<String, Object> row, Map<String, String> field) {
    return row.get(field.getOrDefault("sourceColName", field.get("column")));
  }
}
