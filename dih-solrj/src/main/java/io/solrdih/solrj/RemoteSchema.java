package io.solrdih.solrj;

import io.solrdih.DihException;
import io.solrdih.engine.SchemaView;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.apache.solr.client.solrj.SolrClient;
import org.apache.solr.client.solrj.SolrServerException;
import org.apache.solr.client.solrj.request.schema.SchemaRequest;
import org.apache.solr.common.params.ModifiableSolrParams;

/** Reads a core's fields once through the Schema API. */
public final class RemoteSchema implements SchemaView {
  private final Map<String, Field> fields = new HashMap<>();
  private final Map<String, Field> lowerCase = new HashMap<>();
  private final Set<String> ignored = new HashSet<>();
  private final List<Map<String, Object>> dynamic;

  public RemoteSchema(SolrClient client, String core) {
    // showDefaults makes Solr include multiValued when it comes from the field type.
    ModifiableSolrParams p = new ModifiableSolrParams().set("showDefaults", true);
    try {
      for (Map<String, Object> f : new SchemaRequest.Fields(p).process(client, core).getFields()) {
        Field field = field((String) f.get("name"), f);
        if (field == null) {
          ignored.add((String) f.get("name"));
          continue;
        }
        fields.put(field.name(), field);
        lowerCase.put(field.name().toLowerCase(Locale.ROOT), field);
      }
      dynamic = new SchemaRequest.DynamicFields(p).process(client, core).getDynamicFields();
    } catch (SolrServerException | IOException e) {
      throw new DihException("Cannot read the schema of " + core + ": " + e.getMessage(), e);
    }
  }

  @Override
  public Field field(String name) {
    Field exact = fields.get(name);
    if (exact != null || ignored.contains(name)) {
      return exact;
    }
    // Solr prefers the longest dynamic pattern that matches.
    Map<String, Object> best = null;
    for (Map<String, Object> d : dynamic) {
      String pattern = (String) d.get("name");
      if (matches(pattern, name)
          && (best == null || pattern.length() > ((String) best.get("name")).length())) {
        best = d;
      }
    }
    return best != null
        ? field(name, best)
        : lowerCase.get(name.toLowerCase(Locale.ROOT));
  }

  static boolean matches(String pattern, String name) {
    return pattern.startsWith("*")
        ? name.endsWith(pattern.substring(1))
        : name.startsWith(pattern.substring(0, pattern.length() - 1));
  }

  private static Field field(String name, Map<String, Object> f) {
    if (Stream.of("indexed", "stored", "docValues").allMatch(k -> Boolean.FALSE.equals(f.get(k)))) {
      return null;
    }
    return new Field(name, Boolean.TRUE.equals(f.get("multiValued")), (String) f.get("type"));
  }
}
