# Runbook: Solr DIH replacement

For the people who install and operate it. [COMPATIBILITY.md](COMPATIBILITY.md) lists the differences
from Solr 8. Nothing here has been run against production.

## Build and package

Needs Java 21, Docker with Compose, and Python 3.

```
./mvnw package                        # also runs the unit tests
bash package/package.sh               # writes target/solr-dih-0.1.0.tgz
bash integration-tests/package.sh     # installs it on a clean Solr and checks it
```

The package holds the JARs with the MySQL driver and the JavaScript engine, the Admin UI files, a
Dockerfile, an example handler, the Jenkins script and checksums.

## Install

1. Unpack the package and run `sha256sum -c SHA256SUMS`.
2. Build an image from its `Dockerfile`. Without Docker, copy `lib/*.jar` to `lib` in the Solr
   installation, and run `ui/install.sh <Solr>/server/solr-webapp/webapp` once. It stops if Solr's own
   files are not the ones it knows.
3. Add JDBC drivers for other databases, and your own transformer JARs, to the same `lib` folder.
4. Entries for the old `DataImportHandler` class work as they are. For a new one, put `handler.xml` into each core's `solrconfig.xml`, with the path that Jenkins already uses. If several imports share a core, give each one an entry, and give each XML a `preImportDeleteQuery` for its own documents. Without it, a clean import deletes everything in the core.
5. Copy the DIH XML, unchanged, into the core's `conf` folder or the folder in `-Ddih.config.dir`.
6. Set the values that the XML reads, such as `SOLR_DB_USER` for `${solr.db.user}`. Give Solr a
   database account that can only read.
7. Turn on logins and permissions. See Permissions in the README.
8. Keep the core's data folder on a persistent volume. The import state is in `dih` inside it.

The `lib` elements of an old `solrconfig.xml` are ignored by Solr 10, so the JARs must be in the `lib`
folder above.

### An old `solrconfig.xml` and schema

A configuration from Solr 8.11.4 needed these changes on Solr 10.1.0. Its import entries needed none:

| What | Change |
| --- | --- |
| `<mergeFactor>` | Remove it, or use `mergePolicyFactory`. Solr 10 does not start the core with it. |
| `queryResponseWriter` named `xslt` | Remove it, or install Solr's `scripting` module and use its class. |
| Fields that are neither indexed nor stored, such as `ignored_*` | Imports work. Other programs must not send these fields, because Solr 10.1.0 refuses the document. |
| `lib`, `jmx` | Ignored, with a warning. They can be removed. |
| `luceneMatchVersion` 8.11.4 | Works, with a warning. Change it to `10.0` together with a full rebuild. |

If an import entry fixes `clean` to `false`, rows that disappear from the source stay in the index until
something else deletes them.

Run Solr standalone (`--user-managed`). With leader and follower cores, import on the leader only.

## Check an installation

Before the first import, this tests the XML, classes, scripts and the database connection, and
changes nothing:

```
java -cp "/opt/solr/lib/*:/opt/solr/server/solr-webapp/webapp/WEB-INF/lib/*:/opt/solr/server/lib/ext/*" \
  io.solrdih.solrj.DihCli check data-config.xml http://localhost:8983/solr mycore /tmp/check.properties
```

Then preview a few documents with `command=full-import&debug=true&rows=5`, run a full import with
`clean=true`, and look for `completed` and an empty `run.warnings`.

## Daily operation

| Situation | Action |
| --- | --- |
| Start from Jenkins | `dih-import.sh poll`, as in `job-config.xml`. Also `trigger` and `wait`. Exit code 0 is success. |
| Exit code 2, "still running" | Another import is active. Wait for it, or try again later. |
| Exit code 3 | The client lost contact. Read `command=status&run=<id>` before starting again. |
| `failed` | Read `run.error` and the Solr log. A delta can simply be run again. |
| `interrupted` | Solr stopped during the import. Run a delta again; after a full import, see the next line. |
| `rebuildRequired` | A clean import did not finish. Run a clean full import now, before another program commits: [why](COMPATIBILITY.md#a-clean-full-import-that-does-not-finish). |
| "the checkpoint was not saved" | The data folder is full or read only. Fix that and run the delta again. |
| Changed the XML or the delta rules | `command=reload-config`, then a full import if the mapping changed. |

An import that fails or is cancelled is not rolled back, because that would also undo other clients'
updates. During a clean full import, a search keeps seeing the old documents until a commit that
opens a new searcher. Solr's automatic commits must therefore keep `openSearcher` at `false`.

Run a clean full import when:

- rows were deleted from the table instead of made inactive
- rows changed without a new `updated_at`
- a transaction stayed open longer than `overlapSeconds`, or a database replica was that far behind
- the schema, the XML mapping or the Solr version changed
- MySQL was restored from a backup

## Move from Solr 8

The demo proves the method, not your jobs. For each production core:

1. **Collect** the DIH XML, schema, `solrconfig.xml`, driver versions, transformer JARs, script
   languages, and the exact Jenkins requests. Look for the features that COMPATIBILITY.md lists as
   not supported.
2. **Prepare** the new Solr next to the old one, with a new index. Do not copy the Solr 8 index.
   Convert the schema where Solr 10 needs it.
3. **Check** with `DihCli check`, then a preview. Rebuild transformer JARs that use Solr classes which
   no longer exist.
4. **Compare** both versions on the same, unchanging copy of the database: all IDs and all stored
   fields. `integration-tests/parity` and `demo/million/run.py` show how. Explain every difference.
5. **Measure** a full import, a delta and the searches during both, on hardware like production. Set
   `overlapSeconds` above the longest transaction plus the replica's delay.
6. **Rehearse** a killed import and its recovery, and the steps below.

### Switch over

This needs its own decision and date.

1. Run a clean full import on the new Solr, and then deltas on the usual schedule.
2. Pause the jobs that write to either Solr. Run one last delta on both.
3. Compare the document counts and a sample of documents.
4. Point the searches at the new Solr. Start only the new jobs.
5. Watch failed imports, `run.warnings`, search errors and search times.

### Go back

Keep the old Solr running and its index current, with its own jobs and state, until you decide that
the new one stays.

1. Pause the new jobs.
2. Run a delta on the old Solr if its jobs were paused, and check that it completes.
3. Point the searches at the old Solr.
4. Keep the new Solr's logs and its `dih` folder to find the cause.

To remove only this plugin, restore the previous image, or remove its JARs and the handler and put
back Solr's original web files. The index stays usable without it.

## Upgrade Solr

Change the version in `package/Dockerfile`, `demo/Dockerfile` and `pom.xml`. If the Admin UI changed,
the image build stops and names the line. Run every check in the README again, then rebuild each index.

## The demos

`docker compose -f demo/compose.yaml down -v` deletes only the small demo's data. For the large demo:

```
docker compose -f demo/compose.yaml -f demo/million/compose.yaml up -d --build --wait
python3 demo/million/run.py     # the database import; also fills two cores to compare, and empties them
python3 demo/million/sales.py   # the CSV import
docker compose -f demo/compose.yaml -f demo/million/compose.yaml down -v
```

The first line makes the data once and opens Solr on port 8985. The two scripts are optional: they import,
check and measure. Without them, start the imports yourself, as [demo/README.md](demo/README.md) shows. Put
`BOOKS=10000 SALES=10000` before the first line for a quick version. The measured results for the
[database](demo/million/results.md) and the [CSV file](demo/million/sales-results.md) are from one test machine.
