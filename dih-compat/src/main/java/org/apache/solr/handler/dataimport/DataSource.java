package org.apache.solr.handler.dataimport;

import java.io.Closeable;
import java.util.Properties;

/** Same signature as in Solr 8.11. Custom code can query one; custom sources cannot be configured. */
public abstract class DataSource<T> implements Closeable {
  public abstract void init(Context context, Properties initProps);

  public abstract T getData(String query);

  @Override
  public abstract void close();
}
