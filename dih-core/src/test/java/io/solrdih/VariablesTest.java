package io.solrdih;

import static org.junit.jupiter.api.Assertions.*;

import io.solrdih.engine.Variables;
import java.util.Map;
import org.junit.jupiter.api.Test;

class VariablesTest {
  final Variables v = new Variables(n -> n.equals("solr.x") ? "set" : null);

  @Test
  void rowsWinOverSettingsAndUnknownIsEmpty() {
    v.pushRow("e", Map.of("a", 1));
    assertEquals("1 set []", v.replace("${e.a} ${solr.x} [${e.nope}${nope}]"));
  }

  @Test
  void callsFunctions() {
    v.pushRow("e", Map.of("n", "O'Neil", "d", "2026-03-04 05:06:07"));
    assertEquals("O''Neil", v.replace("${dataimporter.functions.escapeSql(e.n)}"));
    assertEquals("a+b%2Cc", v.replace("${dih.functions.encodeUrl('a b,c')}"));
    assertEquals("a\\:b", v.replace("${dih.functions.escapeQueryChars('a:b')}"));
    assertEquals("04/03/2026", v.replace("${dih.functions.formatDate(e.d, 'dd/MM/yyyy')}"));
    assertEquals(
        "00:00", v.replace("${dih.functions.formatDate('NOW-1DAY/DAY', 'HH:mm', 'en_US', 'UTC')}"));
    assertThrows(
        DihException.class, () -> v.replace("${dih.functions.formatDate('LATER', 'HH')}"));
  }
}
