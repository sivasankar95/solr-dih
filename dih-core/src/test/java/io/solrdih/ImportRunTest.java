package io.solrdih;

import static org.junit.jupiter.api.Assertions.*;

import io.solrdih.config.DeltaRules;
import io.solrdih.engine.Checkpoints;
import io.solrdih.engine.Document;
import io.solrdih.engine.DocumentWriter;
import io.solrdih.engine.Extensions;
import io.solrdih.engine.ImportRequest;
import io.solrdih.engine.ImportRun;
import io.solrdih.engine.ImportStatus.Outcome;
import io.solrdih.engine.RowSource;
import io.solrdih.engine.SchemaView;
import io.solrdih.engine.StateStore;
import io.solrdih.engine.Variables;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ImportRunTest {
  /** Canned results by SQL text. */
  final Map<String, List<Map<String, Object>>> tables = new HashMap<>();
  final List<String> calls = new ArrayList<>();
  final List<Map<String, Object>> docs = new ArrayList<>();
  final Map<String, String> saved = new HashMap<>();
  final List<String> queries = new ArrayList<>();
  boolean legacy;
  boolean storeFails;
  boolean empty;
  DeltaRules rules = DeltaRules.NONE;
  final StateStore store = new StateStore() {
    public Map<String, String> load() {
      return new HashMap<>(saved);
    }

    public void save(Map<String, String> s) {
      if (storeFails) throw new DihException("disk full");
      saved.clear();
      saved.putAll(s);
    }
  };
  RuntimeException checkFailure;
  Runnable onAdd = () -> {};

  final SchemaView schema =
      name -> Set.of("id", "kind", "tags", "day").contains(name)
          ? new SchemaView.Field(name, name.equals("tags"), "string") : null;

  ImportRun run(String xml, ImportRequest request) {
    return new ImportRun(
        DihConfigParserTest.parse("<dataConfig><dataSource driver='d' url='${solr.url}'/><document>"
            + xml + "</document></dataConfig>"),
        rules, request, new Variables(n -> n.equals("solr.url") ? "u" : null), schema,
        (d, t) -> source(), new Checkpoints(store, legacy), Extensions.NONE, new HashMap<>());
  }

  RowSource source() {
    return new RowSource() {
      public void check() {
        if (checkFailure != null) throw checkFailure;
      }

      public Rows query(String sql) {
        queries.add(sql);
        if (!tables.containsKey(sql)) throw new DihException("no such query: " + sql);
        Iterator<Map<String, Object>> i = tables.get(sql).iterator();
        return new Rows() {
          public Map<String, Object> next() {
            return i.hasNext() ? new HashMap<>(i.next()) : null;
          }

          public void close() {}
        };
      }

      public void cancel() {}

      public void close() {
        calls.add("closed");
      }
    };
  }

  final DocumentWriter writer =
      new DocumentWriter() {
        public void add(Document d, java.util.function.Consumer<String> rejected) {
          docs.add(d.fields());
          onAdd.run();
        }

        public void deleteById(String id) {
          calls.add("deleteById " + id);
        }

        public void deleteByQuery(String q) {
          calls.add("delete " + q);
        }

        public boolean isEmpty() {
          return empty;
        }

        public void commit(boolean optimize) {
          calls.add("commit");
        }

        public void close() {}
      };

  @Test
  void cleansOnceImportsAndCommits() {
    tables.put("q", List.of(Map.of("id", "1", "ignored", "x"), Map.of("id", "2")));
    var s = run("<entity name='a' query='q' transformer='TemplateTransformer'>"
            + "<field column='kind' template='Example'/></entity><entity name='b' query='q'/>",
        ImportRequest.fullImport()).execute(writer);
    assertEquals(Outcome.COMPLETED, s.outcome(), s.error());
    assertEquals(4, s.documents());
    assertEquals(Map.of("id", "1", "kind", "Example"), docs.get(0));
    assertEquals(List.of("delete *:*", "commit", "closed", "closed"), calls);
  }

  @Test
  void childRowsAddToTheParentDocument() {
    tables.put("parents", List.of(Map.of("id", 7)));
    tables.put("tags of 7", List.of(Map.of("tags", "x", "id", 99), Map.of("tags", "y")));
    run("<entity name='p' query='parents'><entity name='c' query='tags of ${p.id}'/></entity>",
        ImportRequest.fullImport()).execute(writer);
    // The single-valued id keeps the parent's value.
    assertEquals(List.of(Map.of("id", 7, "tags", List.of("x", "y"))), docs);
  }

  @Test
  void parsesDatesInTransformerOrder() {
    tables.put("q", List.of(Map.of("raw", "2026-01-02")));
    run("<entity name='a' query='q' transformer='TemplateTransformer,DateFormatTransformer'>"
            + "<field column='day' template='${a.raw}' dateTimeFormat='yyyy-MM-dd'/></entity>",
        ImportRequest.fullImport()).execute(writer);
    assertEquals(new java.util.GregorianCalendar(2026, 0, 2).getTime(), docs.get(0).get("day"));
  }

  @Test
  void problemsFoundEarlyLeaveTheIndexAlone() {
    checkFailure = new DihException("database down");
    var down = run("<entity name='a' query='q'/>", ImportRequest.fullImport()).execute(writer);
    checkFailure = null;
    var source = run("<entity name='a' processor='LineEntityProcessor' url='q'/>",
        ImportRequest.fullImport()).execute(writer);
    var feature = run("<entity name='a' query='q' transformer='com.x.Custom'/>",
        ImportRequest.fullImport()).execute(writer);
    var entity = run("<entity name='a' query='q'/>",
        new ImportRequest(
            ImportRequest.Mode.FULL, true, true, false, Set.of("zzz"), Map.of())).execute(writer);
    for (var s : List.of(down, source, feature, entity)) {
      assertEquals(Outcome.FAILED, s.outcome());
    }
    assertEquals("database down", down.error());
    assertTrue(source.error().contains("FileDataSource"));
    assertTrue(feature.error().contains("com.x.Custom"));
    assertFalse(calls.contains("delete *:*"));
  }

  @Test
  void aFailedOrCancelledRunDoesNotCommit() {
    var failed = run("<entity name='a' query='missing'/>", ImportRequest.fullImport()).execute(writer);
    assertEquals(Outcome.FAILED, failed.outcome());

    tables.put("q", List.of(Map.of("id", "1"), Map.of("id", "2")));
    ImportRun r = run("<entity name='a' query='q'/>", ImportRequest.fullImport());
    onAdd = r::cancel;
    assertEquals(Outcome.CANCELLED, r.execute(writer).outcome());
    assertEquals(1, docs.size());
    assertFalse(calls.contains("commit"));
  }

  @Test
  void aColumnWithoutASchemaFieldIsReportedAndSkipped() {
    tables.put("q", List.of(Map.of("id", "1", "nope", "x")));
    var s = run("<entity name='a' query='q'><field column='nope'/></entity>",
        ImportRequest.fullImport()).execute(writer);
    assertEquals(List.of(Map.of("id", "1")), docs);
    assertTrue(s.warnings().get(0).contains("nope"));
  }

  @Test
  void aCacheRunsItsQueryOnce() {
    tables.put("parents", List.of(Map.of("id", 1), Map.of("id", 2), Map.of("id", 3)));
    tables.put("all", List.of(Map.of("k", 1, "tags", "a"), Map.of("k", 3, "tags", "b"),
        Map.of("k", 1, "tags", "c")));
    var s = run("<entity name='p' query='parents'><entity name='c' query='all'"
        + " cacheImpl='SortedMapBackedCache' where='k=p.id'/></entity>",
        ImportRequest.fullImport()).execute(writer);
    assertEquals(2, s.queries());
    assertEquals(List.of(Map.of("id", 1, "tags", List.of("a", "c")), Map.of("id", 2),
        Map.of("id", 3, "tags", List.of("b"))), docs);
  }

  // ---- Delta rules, checkpoints and recovery ----

  static final String PAGES = "<entity name='p' query='pages'/>";
  static final String KEYS = "keys from 2026-01-01 09:58:00 to 2026-01-01 11:00:00";

  void useRules() {
    rules = DeltaRules.parse(new java.io.ByteArrayInputStream((
        "<deltaRules version='1'><entity name='p' idColumn='id' idTemplate='D${dih.key}'"
        + " batchSize='2'><cutoffQuery>now</cutoffQuery>"
        + "<changedKeys>keys from ${dih.since} to ${dih.cutoff}</changedKeys>"
        + "<rows>${dih.query} in ${dih.keys}</rows></entity></deltaRules>").getBytes()));
    tables.put("now", List.of(Map.of("t", "2026-01-01 11:00:00")));
    tables.put("pages", List.of(Map.of("id", "D1")));
    tables.put(KEYS, List.of(Map.of("k", 1), Map.of("k", 2), Map.of("k", 3)));
    tables.put("pages in 1,2", List.of(Map.of("id", "D1")));
    tables.put("pages in 3", List.of(Map.of("id", "D3")));
    saved.put("p.cutoff", "2026-01-01 10:00:00");
  }

  @Test
  void aRuleRefreshesReturnedRowsAndDeletesTheRest() {
    useRules();
    var s = run(PAGES, ImportRequest.deltaImport()).execute(writer);
    assertEquals(Outcome.COMPLETED, s.outcome(), s.error());
    assertEquals(List.of(Map.of("id", "D1"), Map.of("id", "D3")), docs);
    assertEquals(List.of("deleteById D2", "commit", "closed"),
        calls);
    assertEquals("2026-01-01 11:00:00", saved.get("p.cutoff"));
    assertEquals(3, s.changed());
  }

  @Test
  void aRuleNeedsACheckpointFirst() {
    useRules();
    saved.clear();
    var s = run(PAGES, ImportRequest.deltaImport()).execute(writer);
    assertEquals(Outcome.FAILED, s.outcome());
    assertTrue(s.error().contains("full import"));
    run(PAGES, ImportRequest.fullImport()).execute(writer);
    assertEquals("2026-01-01 11:00:00", saved.get("p.cutoff"));
  }

  @Test
  void aRuleNeverDeletesBecauseAQueryFailed() {
    useRules();
    tables.remove("pages in 1,2");
    var s = run("<entity name='p' query='pages' onError='continue'/>",
        ImportRequest.deltaImport()).execute(writer);
    assertEquals(Outcome.FAILED, s.outcome());
    assertEquals(List.of("closed"), calls);
    assertEquals("2026-01-01 10:00:00", saved.get("p.cutoff"));
  }

  @Test
  void aRuleWithTheWrongIdTemplateFails() {
    useRules();
    tables.put("pages in 1,2", List.of(Map.of("id", "X1")));
    var s = run(PAGES, ImportRequest.deltaImport()).execute(writer);
    assertTrue(s.error().contains("idTemplate"));
    assertEquals(List.of("closed"), calls);
  }

  ImportRequest options(ImportRequest.Mode mode, boolean clean, boolean commit) {
    return new ImportRequest(mode, clean, commit, false, Set.of(), Map.of());
  }

  /** Runs an import and says whether it moved the checkpoint. */
  boolean moves(ImportRequest r) {
    saved.put("p.cutoff", "2026-01-01 10:00:00");
    assertEquals(Outcome.COMPLETED, run(PAGES, r).execute(writer).outcome());
    return saved.get("p.cutoff").equals("2026-01-01 11:00:00");
  }

  @Test
  void strictCheckpointsMoveOnlyWhenACommitCoversEverything() {
    useRules();
    var full = ImportRequest.Mode.FULL;
    var delta = ImportRequest.Mode.DELTA;
    assertTrue(moves(options(full, true, true)));
    assertFalse(moves(options(full, true, false)));
    assertFalse(moves(options(full, false, true)));
    empty = true;
    assertTrue(moves(options(full, false, true)));
    empty = false;
    assertTrue(moves(options(delta, false, true)));
    assertFalse(moves(options(delta, false, false)));
    tables.put(KEYS, List.of());
    assertFalse(moves(options(delta, false, true)));

    legacy = true;
    assertTrue(moves(options(full, false, true)));
    assertTrue(moves(options(full, true, false)));
    assertFalse(moves(options(delta, false, true)));
  }

  @Test
  void anUnfinishedCleanImportBlocksDeltasUntilARebuild() {
    useRules();
    tables.remove("pages");
    assertEquals(Outcome.FAILED,
        run(PAGES, ImportRequest.fullImport()).execute(writer).outcome());
    var s = run(PAGES, ImportRequest.deltaImport()).execute(writer);
    assertTrue(s.error().contains("did not finish"), s.error());

    tables.put("pages", List.of(Map.of("id", "D1")));
    run(PAGES, options(ImportRequest.Mode.FULL, false, true)).execute(writer);
    assertEquals(Outcome.FAILED,
        run(PAGES, ImportRequest.deltaImport()).execute(writer).outcome());
    run(PAGES, ImportRequest.fullImport()).execute(writer);
    tables.put("keys from 2026-01-01 10:58:00 to 2026-01-01 11:00:00", List.of());
    assertEquals(Outcome.COMPLETED,
        run(PAGES, ImportRequest.deltaImport()).execute(writer).outcome());
  }

  @Test
  void anUnfinishedCleanImportBlocksDeltasOfSolr8HandlersToo() {
    legacy = true;
    useRules();
    var delta = ImportRequest.deltaImport();
    tables.remove("pages");
    assertEquals(Outcome.FAILED,
        run(PAGES, ImportRequest.fullImport()).execute(writer).outcome());
    calls.clear();
    var s = run(PAGES, delta).execute(writer);
    assertTrue(s.error().contains("did not finish"), s.error());
    assertEquals(List.of("closed"), calls);

    // A limited import does not complete the index either.
    tables.put("pages", List.of(Map.of("id", "D1")));
    var limited = new ImportRequest(
        ImportRequest.Mode.FULL, true, true, false, Set.of(), Map.of(), 0, 1);
    assertEquals(Outcome.COMPLETED, run(PAGES, limited).execute(writer).outcome());
    assertEquals(Outcome.FAILED, run(PAGES, delta).execute(writer).outcome());

    run(PAGES, ImportRequest.fullImport()).execute(writer);
    tables.put("keys from 2026-01-01 10:58:00 to 2026-01-01 11:00:00", List.of());
    assertEquals(Outcome.COMPLETED, run(PAGES, delta).execute(writer).outcome());

    // As in Solr 8, a limited clean import or a clean delta that completes blocks nothing.
    assertEquals(Outcome.COMPLETED, run(PAGES, limited).execute(writer).outcome());
    assertEquals(Outcome.COMPLETED,
        run(PAGES, options(ImportRequest.Mode.DELTA, true, true)).execute(writer).outcome());
    assertEquals(Outcome.COMPLETED, run(PAGES, delta).execute(writer).outcome());
  }

  @Test
  void aCheckpointThatCannotBeSavedFailsTheRun() {
    useRules();
    onAdd = () -> storeFails = true;
    var s = run(PAGES, ImportRequest.deltaImport()).execute(writer);
    assertEquals(Outcome.FAILED, s.outcome());
    assertTrue(s.error().contains("The index was updated"), s.error());
    assertTrue(calls.contains("commit"));
    assertEquals("2026-01-01 10:00:00", saved.get("p.cutoff"));
  }

  @Test
  void aStateThatCannotBeSavedStopsACleanImportBeforeItDeletes() {
    storeFails = true;
    tables.put("q", List.of(Map.of("id", "1")));
    var s = run("<entity name='a' query='q'/>", ImportRequest.fullImport()).execute(writer);
    assertEquals(Outcome.FAILED, s.outcome());
    assertEquals(List.of("closed"), calls);
  }

  @Test
  void aSimpleQueryGetsAKeyConditionForDeltas() {
    tables.put("changed since 1970-01-01 00:00:00", List.of(Map.of("id", 5)));
    tables.put("select id\nfrom t\nwhere a=1 and t.id = 5", List.of(Map.of("id", 5)));
    java.util.TimeZone old = java.util.TimeZone.getDefault();
    java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
    try {
      var s = run("<entity name='a' pk='t.id' query='select id&#10;from t&#10;where a=1'"
          + " deltaQuery='changed since ${dih.last_index_time}'/>",
          ImportRequest.deltaImport()).execute(writer);
      assertEquals(Outcome.COMPLETED, s.outcome(), s.error());
      assertEquals(1, docs.size());
    } finally {
      java.util.TimeZone.setDefault(old);
    }
  }

  @Test
  void limitsNeverMoveTheCheckpointOrDeleteUnreadRows() {
    useRules();
    var delta = new ImportRequest(
        ImportRequest.Mode.DELTA, false, true, false, Set.of(), Map.of(), 2, 5);
    var s = run(PAGES, delta).execute(writer);
    assertEquals(Outcome.COMPLETED, s.outcome(), s.error());
    assertEquals(List.of(Map.of("id", "D3")), docs);
    assertEquals(0, s.deleted());
    assertEquals("2026-01-01 10:00:00", saved.get("p.cutoff"));

    docs.clear();
    tables.put("pages", List.of(Map.of("id", "D1"), Map.of("id", "D2"), Map.of("id", "D3")));
    var full = new ImportRequest(
        ImportRequest.Mode.FULL, true, true, false, Set.of(), Map.of(), 1, 1);
    run(PAGES, full).execute(writer);
    assertEquals(List.of(Map.of("id", "D2")), docs);
    assertTrue(saved.containsKey("_rebuild.p"));
    assertEquals("2026-01-01 10:00:00", saved.get("p.cutoff"));
  }

  @Test
  void validatingChangesNothing() {
    useRules();
    var before = new HashMap<>(saved);
    run(PAGES, ImportRequest.fullImport()).validate();
    assertThrows(DihException.class,
        () -> run("<entity name='p' transformer='com.x.Missing' query='pages'/>",
            ImportRequest.fullImport()).validate());
    assertEquals(List.of("closed"), calls);
    assertEquals(before, saved);
  }
}
