package io.solrdih.config;

import java.util.List;
import java.util.Map;

/**
 * A parsed data-config.xml. Attribute text is kept exactly as written; variables are resolved later.
 *
 * @param documentAttributes attributes of {@code <document>}, which name event listeners
 * @param script the {@code <script>} element, or null
 * @param functions class name by function name, from {@code <function>} elements
 * @param propertyWriter attributes of {@code <propertyWriter>}, of which only the date format is used
 * @param unsupported features found in the XML that this version cannot run; an import must refuse
 *     to start while the list is not empty
 */
public record DihConfig(
    List<DataSourceDef> dataSources,
    List<EntityDef> entities,
    Map<String, String> documentAttributes,
    Script script,
    Map<String, String> functions,
    Map<String, String> propertyWriter,
    List<String> unsupported) {

  public record Script(String language, String text) {}


  /** A {@code <dataSource>} element; {@code name} is null for an unnamed one. */
  public record DataSourceDef(String name, Map<String, String> attributes) {}

  /** A {@code <field>} element. */
  public record FieldDef(String column, Map<String, String> attributes) {
    /** The Solr field name, which defaults to the column. */
    public String name() {
      return attributes.getOrDefault("name", column);
    }
  }

  /**
   * An {@code <entity>} element.
   *
   * @param docRoot whether each row of this entity produces one Solr document
   * @param nested whether each row becomes a nested document of its parent
   */
  public record EntityDef(
      String name,
      Map<String, String> attributes,
      List<FieldDef> fields,
      List<EntityDef> children,
      boolean docRoot,
      boolean nested) {
    /** Whether the rows are the lines of a file. */
    public boolean readsLines() {
      return attributes.getOrDefault("processor", "").endsWith("LineEntityProcessor");
    }

    public String attribute(String key) {
      return attributes.get(key);
    }
  }

  /**
   * Finds the data source an entity asks for. As in Solr 8, a missing name means the unnamed source.
   * If every source has a name, it means the first one.
   */
  public DataSourceDef dataSource(String name) {
    for (DataSourceDef d : dataSources) {
      if (name == null ? d.name() == null : name.equals(d.name())) {
        return d;
      }
    }
    return name == null && !dataSources.isEmpty() ? dataSources.get(0) : null;
  }
}
