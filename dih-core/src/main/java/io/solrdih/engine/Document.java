package io.solrdih.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One Solr document. A field value that is a {@code List} holds several values. */
public final class Document {
  private final Map<String, Object> fields = new LinkedHashMap<>();
  private final List<Document> children = new ArrayList<>();
  final Map<String, Object> session = new HashMap<>();

  public Map<String, Object> fields() {
    return fields;
  }

  /** Nested documents, from entities marked {@code child="true"}. */
  public List<Document> children() {
    return children;
  }
}
