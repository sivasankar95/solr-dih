package io.solrdih.solrj;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class RemoteSchemaTest {
  @Test
  void matchesDynamicFieldPatterns() {
    assertTrue(RemoteSchema.matches("*_s", "name_s"));
    assertTrue(RemoteSchema.matches("attr_*", "attr_x"));
    assertFalse(RemoteSchema.matches("*_s", "name_i"));
  }
}
