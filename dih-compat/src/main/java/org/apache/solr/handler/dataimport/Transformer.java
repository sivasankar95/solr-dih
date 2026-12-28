package org.apache.solr.handler.dataimport;

import java.util.Map;

/** Same signature as in Solr 8.11, so existing compiled transformers link against it. */
public abstract class Transformer {
  /** @return the row, a {@code List} of rows, or null to drop the row */
  public abstract Object transformRow(Map<String, Object> row, Context context);
}
