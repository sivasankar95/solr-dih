package io.solrdih.engine;

import java.util.Map;

/** Changes one row. */
public interface RowTransformer {
  /**
   * @return a row (often the same map), a {@code List} of rows to split it, or null to drop it
   */
  Object transform(Map<String, Object> row, RowContext context);
}
