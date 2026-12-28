package org.apache.solr.handler.dataimport;

/** Same signature as in Solr 8.11. */
public interface EventListener {
  void onEvent(Context ctx);
}
