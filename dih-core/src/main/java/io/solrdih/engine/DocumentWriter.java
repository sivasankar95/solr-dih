package io.solrdih.engine;

import java.util.function.Consumer;

/** Where documents go. */
public interface DocumentWriter extends AutoCloseable {
  /**
   * Adds or replaces a document.
   *
   * @param rejected called with the reason if Solr refuses this document. A writer that sends
   *     batches may call it later, up to the commit. Other problems are thrown.
   */
  void add(Document document, Consumer<String> rejected);

  void deleteById(String id);

  void deleteByQuery(String query);

  /** Must not return before the changes would survive a crash. */
  void commit(boolean optimize);

  /** Whether the target holds no searchable documents. */
  boolean isEmpty();

  @Override
  void close();
}
