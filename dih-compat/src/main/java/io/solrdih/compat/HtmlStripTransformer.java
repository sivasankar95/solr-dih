package io.solrdih.compat;

import io.solrdih.DihException;
import io.solrdih.engine.RowContext;
import io.solrdih.engine.RowTransformer;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.apache.lucene.analysis.charfilter.HTMLStripCharFilter;

/** Removes markup from fields that set {@code stripHTML="true"}, with the filter Solr 8 used. */
final class HtmlStripTransformer implements RowTransformer {
  @Override
  public Object transform(Map<String, Object> row, RowContext context) {
    for (Map<String, String> field : context.fields()) {
      String column = field.get("column");
      Object value = row.get(column);
      if (value == null || !"true".equals(context.variables().replace(field.get("stripHTML")))) {
        continue;
      }
      if (value instanceof List<?> l) {
        row.put(
            column,
            l.stream().filter(Objects::nonNull).map(v -> strip(v.toString())).toList());
      } else {
        row.put(column, strip(value.toString()));
      }
    }
    return row;
  }

  private static String strip(String html) {
    try (Reader r = new HTMLStripCharFilter(new StringReader(html))) {
      StringWriter out = new StringWriter();
      r.transferTo(out);
      return out.toString();
    } catch (IOException e) {
      throw new DihException("Cannot strip HTML", e);
    }
  }
}
