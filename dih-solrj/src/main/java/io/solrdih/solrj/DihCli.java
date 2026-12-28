package io.solrdih.solrj;

import io.solrdih.compat.Solr8Extensions;
import io.solrdih.config.DeltaRules;
import io.solrdih.config.DihConfig;
import io.solrdih.config.DihConfigParser;
import io.solrdih.engine.Checkpoints;
import io.solrdih.engine.FileStateStore;
import io.solrdih.engine.ImportRequest;
import io.solrdih.engine.ImportRun;
import io.solrdih.engine.ImportStatus;
import io.solrdih.engine.Variables;
import io.solrdih.jdbc.JdbcRowSource;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.solr.client.solrj.SolrClient;
import org.apache.solr.client.solrj.impl.HttpJdkSolrClient;

/**
 * Runs an import from outside Solr, and shows how an application calls the library.
 *
 * <p>Usage: {@code DihCli check|full|delta <data-config.xml> <solr base url> <core> <state file>
 * [<delta rules.xml>]}. {@code check} changes nothing. A variable such as {@code ${solr.db.user}} comes from the system property of
 * that name or from {@code SOLR_DB_USER}.
 */
public final class DihCli {
  private DihCli() {}

  public static void main(String[] args) throws Exception {
    if (args.length < 5 || args.length > 6 || !List.of("check", "full", "delta").contains(args[0])) {
      System.err.println(
          "Usage: DihCli check|full|delta <data-config.xml> <solr base url> <core> <state file>"
              + " [<delta rules.xml>]");
      System.exit(2);
    }
    DihConfig config;
    try (InputStream in = Files.newInputStream(Path.of(args[1]))) {
      config = DihConfigParser.parse(in);
    }
    DeltaRules rules = DeltaRules.NONE;
    if (args.length == 6) {
      try (InputStream in = Files.newInputStream(Path.of(args[5]))) {
        rules = DeltaRules.parse(in);
      }
    }
    ImportStatus s;
    try (SolrClient client = new HttpJdkSolrClient.Builder(args[2]).build()) {
      ImportRun run =
          new ImportRun(
              config,
              rules,
              args[0].equals("delta") ? ImportRequest.deltaImport() : ImportRequest.fullImport(),
              new Variables(DihCli::setting),
              new RemoteSchema(client, args[3]),
              JdbcRowSource.factory(DihCli.class.getClassLoader()),
              new Checkpoints(new FileStateStore(Path.of(args[4])), false),
              new Solr8Extensions(DihCli.class.getClassLoader(), null),
              new ConcurrentHashMap<>());
      if (args[0].equals("check")) {
        run.validate();
        System.out.println("The configuration, classes and connections are fine");
        return;
      }
      s = run.execute(new SolrJWriter(client, args[3]));
    }
    System.out.printf(
        "%s: %d rows read, %d documents written, %d deleted in %d ms%n",
        s.outcome(), s.rows(), s.documents(), s.deleted(), s.elapsed().toMillis());
    if (s.outcome() != ImportStatus.Outcome.COMPLETED) {
      System.err.println(s.error());
      System.exit(1);
    }
  }

  private static String setting(String name) {
    String v = System.getProperty(name);
    return v != null ? v : System.getenv(name.toUpperCase(Locale.ROOT).replace('.', '_'));
  }
}
