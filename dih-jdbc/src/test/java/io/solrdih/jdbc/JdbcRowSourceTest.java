package io.solrdih.jdbc;

import static org.junit.jupiter.api.Assertions.*;

import io.solrdih.DihException;
import io.solrdih.config.DihConfig.DataSourceDef;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JdbcRowSourceTest {
  static JdbcRowSource source(String driver) {
    return new JdbcRowSource(
        new DataSourceDef(null, Map.of("driver", driver, "url", "jdbc:h2:mem:t")),
        Map.of(),
        JdbcRowSourceTest.class.getClassLoader());
  }

  @Test
  void readsLabelsAndSolr8Types() {
    try (var s = source("org.h2.Driver");
        var rows = s.query("SELECT 1 AS \"n\", CAST(5 AS DECIMAL(10,0)) AS \"d\", NULL AS \"x\"")) {
      var row = rows.next();
      assertEquals(1, row.get("n"));
      assertEquals("5", row.get("d"));
      assertTrue(row.containsKey("x"));
      assertNull(rows.next());
    }
  }

  @Test
  void reportsAMissingDriver() {
    var e = assertThrows(DihException.class, () -> source("no.such.Driver").check());
    assertTrue(e.getMessage().contains("no.such.Driver"));
  }

  @Test
  void updatesOldMySqlSettings() {
    assertEquals("com.mysql.cj.jdbc.Driver", JdbcRowSource.currentDriver("com.mysql.jdbc.Driver"));
    assertEquals(
        "jdbc:mysql://h/d?zeroDateTimeBehavior=CONVERT_TO_NULL&a=b",
        JdbcRowSource.currentUrl("jdbc:mysql://h/d?zeroDateTimeBehavior=convertToNull&a=b"));
  }
}
