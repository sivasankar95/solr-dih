package io.solrdih.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class RedactionTest {
  @Test
  void hidesSecretsAndKeepsTheRest() {
    assertEquals(
        "<dataSource url=\"jdbc:mysql://h/db?useSSL=true&amp;password=***&amp;x=1\" user=\"u\""
            + " password = \"***\" encryptKeyFile='***'/>",
        Redaction.hideSecrets(
            "<dataSource url=\"jdbc:mysql://h/db?useSSL=true&amp;password=a$1&amp;x=1\" user=\"u\""
                + " password = \"p&gt;q\" encryptKeyFile='/k'/>"));
    assertEquals(
        "url=\"jdbc:mysql://bob:***@h/db\" password=\"${solr.db.password}\"",
        Redaction.hideSecrets("url=\"jdbc:mysql://bob:p@ss@h/db\" password=\"${solr.db.password}\""));
    String sql = "<entity query=\"SELECT id FROM t WHERE url = 'http://x/' AND a = 1\"/>";
    assertEquals(sql, Redaction.hideSecrets(sql));
  }
}
