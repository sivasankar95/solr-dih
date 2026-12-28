package io.solrdih.engine;

import io.solrdih.config.DihConfig.DataSourceDef;
import java.util.Map;

/** Supplies rows to one entity. An instance is used by one import at a time. */
public interface RowSource extends AutoCloseable {
  /** Proves the source can be reached. Called before anything is deleted. */
  void check();

  Rows query(String sql);

  /** Stops a query that is running on another thread. */
  void cancel();

  @Override
  void close();

  /** Rows of one query, read one at a time. */
  interface Rows extends AutoCloseable {
    /** Returns the next row, or null at the end. The caller may change the map. */
    Map<String, Object> next();

    @Override
    void close();
  }

  /** Creates a source from its definition, with variables already resolved. */
  interface Factory {
    /** @param columnTypes schema type by column, for sources that set {@code convertType} */
    RowSource create(DataSourceDef resolved, Map<String, String> columnTypes);
  }
}
