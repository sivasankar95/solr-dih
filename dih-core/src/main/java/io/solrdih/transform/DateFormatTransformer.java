package io.solrdih.transform;

import io.solrdih.engine.RowContext;
import io.solrdih.engine.RowTransformer;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Parses text into dates for fields that set {@code dateTimeFormat}. */
final class DateFormatTransformer implements RowTransformer {
  private static final Logger log = LoggerFactory.getLogger(DateFormatTransformer.class);

  @Override
  public Object transform(Map<String, Object> row, RowContext context) {
    for (Map<String, String> field : context.fields()) {
      String format = context.variables().replace(field.get("dateTimeFormat"));
      Object source = Transformers.source(row, field);
      if (format == null || source == null) {
        continue;
      }
      String tag = field.get("locale");
      Locale locale = tag == null ? Locale.ENGLISH : Locale.forLanguageTag(tag);
      SimpleDateFormat parser = new SimpleDateFormat(format, locale);
      try {
        if (source instanceof List<?> values) {
          List<Date> out = new ArrayList<>();
          for (Object v : values) {
            out.add(parse(parser, v));
          }
          row.put(field.get("column"), out);
        } else {
          row.put(field.get("column"), parse(parser, source));
        }
      } catch (ParseException e) {
        // Solr 8 also logs and keeps the original value.
        log.warn("Column {} does not match dateTimeFormat {}", field.get("column"), format);
      }
    }
    return row;
  }

  private static Date parse(SimpleDateFormat parser, Object value) throws ParseException {
    String text = value == null ? "" : value.toString().trim();
    return text.isEmpty() ? null : parser.parse(text);
  }
}
