package io.solrdih;

import static org.junit.jupiter.api.Assertions.*;

import io.solrdih.config.DihConfig;
import io.solrdih.config.DihConfigParser;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DihConfigParserTest {
  static DihConfig parse(String xml) {
    return DihConfigParser.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void theDemoFileIsFullySupported() throws Exception {
    try (var in = Files.newInputStream(Path.of("../demo/cores/shop/conf/books.xml"))) {
      DihConfig c = DihConfigParser.parse(in);
      assertEquals("book", c.entities().get(0).name());
      assertTrue(c.entities().get(0).docRoot());
      assertEquals(java.util.List.of(), c.unsupported());
    }
  }

  @Test
  void rootEntityFalseMovesDocumentsToTheChild() {
    var outer =
        parse("<dataConfig><document><entity name='a' rootEntity='false'><entity name='b'>"
                + "<entity name='c'/></entity></entity></document></dataConfig>")
            .entities().get(0);
    var b = outer.children().get(0);
    assertFalse(outer.docRoot());
    assertTrue(b.docRoot());
    assertFalse(b.children().get(0).docRoot());
  }

  @Test
  void listsWhatItCannotRun() {
    var c =
        parse("<dataConfig><propertyWriter type='com.x.W'/><document><entity name='a'"
            + " cacheImpl='com.x.Cache' processor='XPathEntityProcessor'/></document></dataConfig>");
    assertEquals(3, c.unsupported().size(), c.unsupported().toString());
  }

  @Test
  void doesNotReadExternalEntities(@TempDir Path dir) throws Exception {
    Path secret = Files.writeString(dir.resolve("secret"), "TOP");
    String xml =
        "<!DOCTYPE dataConfig [<!ENTITY x SYSTEM '" + secret.toUri() + "'>]>"
            + "<dataConfig><document><entity name='a' query='q'>&x;</entity></document></dataConfig>";
    try {
      assertFalse(parse(xml).toString().contains("TOP"));
    } catch (DihException e) {
      assertFalse(e.getMessage().contains("TOP"));
    }
  }
}
