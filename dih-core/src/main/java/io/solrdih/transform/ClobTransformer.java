package io.solrdih.transform;

import io.solrdih.DihException;
import io.solrdih.engine.RowContext;
import io.solrdih.engine.RowTransformer;
import java.io.IOException;
import java.io.Reader;
import java.io.StringWriter;
import java.sql.Clob;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/** Reads CLOB columns into text for fields that set {@code clob="true"}. */
final class ClobTransformer implements RowTransformer {
  @Override
  public Object transform(Map<String, Object> row, RowContext context) {
    for (Map<String, String> field : context.fields()) {
      if (!"true".equals(field.get("clob"))) {
        continue;
      }
      Object source = Transformers.source(row, field);
      if (source instanceof Clob c) {
        row.put(field.get("column"), read(c));
      } else if (source instanceof List<?> values) {
        row.put(
            field.get("column"),
            values.stream().filter(Clob.class::isInstance).map(c -> read((Clob) c)).toList());
      }
    }
    return row;
  }

  private static String read(Clob clob) {
    try (Reader r = clob.getCharacterStream()) {
      StringWriter out = new StringWriter();
      r.transferTo(out);
      return out.toString();
    } catch (SQLException | IOException e) {
      throw new DihException("Cannot read a CLOB column", e);
    }
  }
}
