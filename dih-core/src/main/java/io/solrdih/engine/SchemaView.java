package io.solrdih.engine;

/** What the engine needs to know about the target schema. */
public interface SchemaView {
  /**
   * @param name the field name as the schema spells it
   * @param type the name of its field type
   */
  record Field(String name, boolean multiValued, String type) {}

  /**
   * Finds a field, including dynamic ones. If there is no exact match, implementations try declared
   * fields without regard to case, as Solr 8 did. Returns null when nothing matches.
   * It also returns null for a field that Solr neither indexes nor stores: Solr 10.1.0 refuses
   * documents with a value for one (a NullPointerException in StrField), where Solr 8 ignored it.
   */
  Field field(String name);
}
