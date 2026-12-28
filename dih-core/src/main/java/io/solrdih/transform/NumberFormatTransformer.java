package io.solrdih.transform;

import io.solrdih.DihException;
import io.solrdih.engine.RowContext;
import io.solrdih.engine.RowTransformer;
import java.text.NumberFormat;
import java.text.ParsePosition;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Parses text such as {@code 1,200} into numbers for fields that set {@code formatStyle}. */
final class NumberFormatTransformer implements RowTransformer {
  @Override
  public Object transform(Map<String, Object> row, RowContext context) {
    for (Map<String, String> field : context.fields()) {
      String style = context.variables().replace(field.get("formatStyle"));
      Object source = Transformers.source(row, field);
      if (style == null || source == null) {
        continue;
      }
      String tag = context.variables().replace(field.get("locale"));
      NumberFormat format =
          format(style, tag == null ? Locale.ROOT : Locale.forLanguageTag(tag));
      String column = field.get("column");
      if (source instanceof List<?> values) {
        List<Number> out = new ArrayList<>();
        for (Object v : values) {
          out.add(parse(format, v.toString(), column));
        }
        row.put(column, out);
      } else if (!source.toString().isBlank()) {
        row.put(column, parse(format, source.toString(), column));
      }
    }
    return row;
  }

  /** Returns null for an unknown style, which Solr 8 turned into an empty value. */
  private static NumberFormat format(String style, Locale locale) {
    return switch (style.toLowerCase(Locale.ROOT)) {
      case "number" -> NumberFormat.getNumberInstance(locale);
      case "integer" -> NumberFormat.getIntegerInstance(locale);
      case "currency" -> NumberFormat.getCurrencyInstance(locale);
      case "percent" -> NumberFormat.getPercentInstance(locale);
      default -> null;
    };
  }

  private static Number parse(NumberFormat format, String text, String column) {
    if (format == null) {
      return null;
    }
    ParsePosition at = new ParsePosition(0);
    Number n = format.parse(text, at);
    if (at.getIndex() != text.length()) {
      throw new DihException("Column " + column + " does not hold a number in the expected format");
    }
    return n;
  }
}
