package io.solrdih.config;

import io.solrdih.DihException;
import io.solrdih.config.DihConfig.DataSourceDef;
import io.solrdih.config.DihConfig.EntityDef;
import io.solrdih.config.DihConfig.FieldDef;
import io.solrdih.config.DihConfig.Script;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.w3c.dom.Element;

/** Reads an unchanged Solr 8 DIH XML file without resolving anything outside it. */
public final class DihConfigParser {
  private DihConfigParser() {}

  public static DihConfig parse(InputStream in) {
    Element root = Xml.read(in, "DIH XML");
    if (!"dataConfig".equals(root.getTagName())) {
      throw new DihException("The root element must be <dataConfig>");
    }

    List<String> unsupported = new ArrayList<>();
    List<DataSourceDef> sources = new ArrayList<>();
    Element document = null;
    Script script = null;
    Map<String, String> propertyWriter = Map.of();
    Map<String, String> functions = new LinkedHashMap<>();
    for (Element e : Xml.children(root)) {
      switch (e.getTagName()) {
        case "dataSource" -> sources.add(dataSource(e, unsupported));
        case "document" -> document = e;
        case "script" -> {
          Map<String, String> a = Xml.attributes(e);
          script =
              new Script(a.getOrDefault("language", "JavaScript"), e.getTextContent().trim());
        }
        case "function" -> {
          Map<String, String> a = Xml.attributes(e);
          if (a.get("name") == null || a.get("class") == null) {
            throw new DihException("Every <function> needs a name and a class");
          }
          functions.put(a.get("name"), a.get("class"));
        }
        case "propertyWriter" -> {
          propertyWriter = Xml.attributes(e);
          String type = propertyWriter.getOrDefault("type", "SimplePropertiesWriter");
          if (!"SimplePropertiesWriter".equals(simpleName(type))) {
            unsupported.add("propertyWriter type " + type);
          }
        }
        default -> unsupported.add("<" + e.getTagName() + ">");
      }
    }
    if (document == null) {
      throw new DihException("The XML has no <document> element");
    }
    List<EntityDef> entities = new ArrayList<>();
    Set<String> names = new HashSet<>();
    for (Element e : Xml.children(document)) {
      if ("entity".equals(e.getTagName())) {
        entities.add(entity(e, false, names, unsupported));
      }
    }
    if (entities.isEmpty()) {
      throw new DihException("The <document> element has no <entity>");
    }
    return new DihConfig(
        List.copyOf(sources), List.copyOf(entities), Xml.attributes(document), script,
        functions, propertyWriter, List.copyOf(unsupported));
  }

  private static DataSourceDef dataSource(Element e, List<String> unsupported) {
    Map<String, String> a = Xml.attributes(e);
    String type = a.getOrDefault("type", "JdbcDataSource");
    if (!List.of("JdbcDataSource", "FileDataSource").contains(simpleName(type))) {
      unsupported.add("dataSource type " + type);
    }
    if (a.containsKey("jndiName")) {
      unsupported.add("dataSource attribute jndiName");
    }
    return new DataSourceDef(a.get("name"), a);
  }

  private static EntityDef entity(
      Element e, boolean docRootAbove, Set<String> names, List<String> unsupported) {
    Map<String, String> a = Xml.attributes(e);
    String name = a.get("name");
    if (name == null || name.isBlank()) {
      throw new DihException("Every <entity> needs a name");
    }
    if (name.contains(".")) {
      throw new DihException("Entity name '" + name + "' must not contain a period");
    }
    if (!names.add(name)) {
      throw new DihException("Two entities are named '" + name + "'");
    }
    // The first entity on a path that does not say rootEntity="false" produces the documents.
    boolean docRoot = !docRootAbove && !"false".equalsIgnoreCase(a.get("rootEntity"));

    String where = "entity '" + name + "': ";
    String processor = a.getOrDefault("processor", "SqlEntityProcessor");
    if (!List.of("SqlEntityProcessor", "CachedSqlEntityProcessor", "LineEntityProcessor")
        .contains(simpleName(processor))) {
      unsupported.add(where + "processor " + processor);
    }
    String cache = a.get("cacheImpl");
    if (cache != null && !"SortedMapBackedCache".equals(simpleName(cache))) {
      unsupported.add(where + "cacheImpl " + cache);
    }
    List<FieldDef> fields = new ArrayList<>();
    List<EntityDef> children = new ArrayList<>();
    for (Element c : Xml.children(e)) {
      if ("field".equals(c.getTagName())) {
        Map<String, String> fa = Xml.attributes(c);
        if (fa.get("column") == null) {
          throw new DihException(where + "a <field> has no column");
        }
        fields.add(new FieldDef(fa.get("column"), fa));
      } else if ("entity".equals(c.getTagName())) {
        children.add(entity(c, docRootAbove || docRoot, names, unsupported));
      }
    }
    return new EntityDef(name, a, List.copyOf(fields), List.copyOf(children), docRoot,
        "true".equals(a.get("child")));
  }

  /** Accepts both {@code JdbcDataSource} and its full Solr 8 class name. */
  private static String simpleName(String cls) {
    String prefix = "org.apache.solr.handler.dataimport.";
    return cls.startsWith(prefix) ? cls.substring(prefix.length()) : cls;
  }
}
