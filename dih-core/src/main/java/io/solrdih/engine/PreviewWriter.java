package io.solrdih.engine;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** Keeps the documents instead of writing them. Nothing reaches the index. */
public final class PreviewWriter implements DocumentWriter {
  private final List<Document> documents = new CopyOnWriteArrayList<>();

  public List<Document> documents() {
    return documents;
  }

  @Override
  public void add(Document document, Consumer<String> rejected) {
    documents.add(document);
  }

  @Override
  public void deleteById(String id) {}

  @Override
  public void deleteByQuery(String query) {}

  @Override
  public void commit(boolean optimize) {}

  @Override
  public boolean isEmpty() {
    return false;
  }

  @Override
  public void close() {}
}
