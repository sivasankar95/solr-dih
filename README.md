# Solr DIH replacement

Runs existing Solr 8 Data Import Handler (DIH) XML on Solr 10.1.0: a Java library, a Solr plugin and a
Dataimport screen in the Admin UI. The demo and the tests use made-up tables.

## Run the demo

Needs Java 21 or later and Docker with Compose.

```
./mvnw package
docker compose -f demo/compose.yaml up -d --build --wait
bash integration-tests/run.sh
python3 integration-tests/one_core.py
python3 integration-tests/delta.py
python3 integration-tests/jenkins.py
python3 integration-tests/secured.py
bash integration-tests/package.sh
```

The first two lines are enough to try it. The others are checks: the plugin and the Java client, three
imports in one core, deltas and recovery (restarts the demo's Solr), the Jenkins modes, permissions (needs
Playwright), and the package on a clean Solr. Then open http://localhost:8983/solr/#/shop/dataimport
and choose one of the three import handlers. Set `SOLR_PORT` if 8983 is taken.
[demo/README.md](demo/README.md) shows how to import and search in the Admin UI, and
[demo/million/README.md](demo/million/README.md) goes step by step from the build to 10 million records.

Stop it with `docker compose -f demo/compose.yaml down`. Add `-v` to delete the demo data too, which
is also how to load a changed `demo/mysql` script. The browser check is `integration-tests/admin-ui.cjs`.

Installing, daily operation, moving from Solr 8 and going back are in [RUNBOOK.md](RUNBOOK.md).

## Layout

| Folder | Purpose |
| --- | --- |
| `dih-core` | XML parsing, variables, transformers and the import engine. No Solr dependency. |
| `dih-jdbc` | JDBC connections and streaming reads. |
| `dih-compat` | Runs transformers, scripts, functions and listeners written for Solr 8. |
| `dih-solrj` | Runs an import from any Java application. `DihCli` is a working example. |
| `dih-solr-plugin` | The request handler. A core can have several, such as `/dataimport-books` and `/dataimport-sales`. |
| `dih-ui` | The Dataimport screen, laid out like the one in Solr 8, and the script that adds it to Solr's Admin UI. It lists the import handlers in the selected core's own `solrconfig.xml`. |
| `demo` | MySQL, a CSV file, Solr and the DIH XML of three imports into one core. [How to try it](demo/README.md). |
| `demo/million` | The same demo with ten million books and ten million sales in one core. [Step by step](demo/million/README.md). Also its checks, and measured results for the [database](demo/million/results.md) and the [CSV file](demo/million/sales-results.md). |
| `package` | Builds the archive to install. |
| `integration-tests` | Checks against the running demo. `parity` compares with Solr 8.11.4. |

## Settings in the XML

`${solr.*}` values come from core properties, system properties or environment variables, so
`${solr.db.user}` reads `SOLR_DB_USER`.

## What works now

- `full-import`, `import`, `delta-import`, `status`, `abort`, `reload-config` and `show-config`, with
  `clean`, `commit`, `optimize`, `entity`, `synchronous`, `start`, `rows` and `debug`.
- All of Solr 8's built-in transformers and functions, JavaScript in the XML, and custom transformers,
  functions and event listeners.
- Several data sources, nested entities, nested documents, caches, zipper joins, `onError` and the
  special `$` columns.

[COMPATIBILITY.md](COMPATIBILITY.md) lists the cases compared with a real Solr 8.11.4, the differences
and what is not supported.

To repeat the comparison, after building the demo image:

```
docker compose -f demo/compose.yaml build
bash integration-tests/parity/run.sh
```

## Files, and entries kept from Solr 8

`FileDataSource` with `LineEntityProcessor` reads a file line by line into the column `rawLine`, with
`basePath`, `encoding`, `acceptLineRegex` and `skipLineRegex`. Solr 8 ignored `header` and `separator`, and
so does this: the header line reaches the script like any other line. The path is one that Solr can read.
If the file is missing, the import fails before it deletes anything.

A `requestHandler` entry with the class `org.apache.solr.handler.dataimport.DataImportHandler` works as it
is. Because it comes from Solr 8, it also keeps two of its rules:

- It runs next to imports of other handlers on the same core (`parallel=true`). A new entry waits its turn.
- It saves its last index time when Solr 8 did (`checkpoint=legacy`).

Both can be set in the handler's `defaults`. Settings in `invariants`, such as `clean=false`, cannot be
changed by a request, and the Dataimport screen shows that.

The demo runs MySQL 8.4. `MYSQL_IMAGE=mysql:8.0` starts it on another version.

## Delta imports

A delta import uses `deltaQuery`, `deltaImportQuery`, `deletedPkQuery` and `parentDeltaQuery` from the
XML, as Solr 8 did. The XML of the demo cannot use them: it has no `deltaQuery`, and its
`deletedPkQuery` is not valid SQL. `demo/cores/shop/conf/books.delta.xml` supplies the missing SQL, so the
DIH XML stays as it is. The handler setting `deltaRules` names that file.

For another table, change the names in that file. The conditions are:

- `changedKeys` returns the ID of every book that may have changed. That includes books whose
  author, illustrator or narrator changed.
- `rows` reuses the query from the XML through `${dih.query}`. This works when that query ends inside
  its `WHERE` clause. Otherwise write out the full query.
- `idTemplate` builds the Solr ID from the key. A changed book that `rows` does not return is deleted.
- `cutoffQuery` uses the time zone of the `updated_at` column.
- Every change must update `updated_at`, and books must be marked as out of print, not removed
  from the table.

To replace only a query, use `<deltaQuery>`, `<deltaImportQuery>`, `<deletedPkQuery>` or
`<parentDeltaQuery>` inside `<entity>`. The value replaces the one in the XML.

Each import takes the database's time before it reads. The next delta starts 120 seconds before that
time (`overlapSeconds`), to find changes from transactions that were still open. A transaction that
stays open longer than that can be missed.

### Checkpoints and recovery

The times are kept in `dih/<handler>.properties` in the core's data directory, which must be on a
persistent volume. The first delta with a rules file needs a clean full import before it.

| What happened | What to do |
| --- | --- |
| A delta failed, or Solr stopped during it | Run the delta again. It repeats the same period. |
| The checkpoint could not be saved | The import fails, although the index was updated. Fix the disk and run the delta again. |
| A clean import failed, was aborted, or Solr stopped during it | `rebuildRequired` is shown and deltas of that handler are refused, also with `checkpoint=legacy`. Run a clean full import soon: [why](COMPATIBILITY.md#a-clean-full-import-that-does-not-finish). |

The checkpoint moves only after a commit. A delta with no changes, `commit=false`, and a full import
with `clean=false` into a core that has documents leave it as it was. Set `checkpoint` to `legacy` in
the handler's defaults for Solr 8's rules, which also saved the time in the last two cases.

`clean` in the handler's defaults applies to full imports only. A delta import cleans only when the
request itself says `clean=true`, and then only the changed documents are left.

## Jenkins

Existing requests to the handler's address keep working, with GET or POST. `demo/jenkins/dih-import.sh`
is a ready shell step for all three ways of working, with exit codes that Jenkins understands:

```
dih-import.sh trigger http://localhost:8983/solr/shop/dataimport-books delta-import
dih-import.sh poll    http://localhost:8983/solr/shop/dataimport-books delta-import
dih-import.sh wait    http://localhost:8983/solr/shop/dataimport-books full-import clean=true
```

Use `poll` for scheduled jobs. The script needs only Bash, `curl` and standard tools. `demo/jenkins/job-config.xml`
is a complete sample job without plugins.

- `idle` does not mean success. Read `run.outcome`, which is `running`, `completed`, `failed`,
  `cancelled` or `interrupted`. A failed synchronous import still answers with HTTP 200, as in Solr 8.
- The answer to a start request has `run.id`. `command=status&run=<id>` follows that import even after
  a later one has started, and `command=abort&run=<id>` stops only that one. Solr remembers the last
  100 runs of each handler until it restarts or the core reloads.
- If an import is active, a start request is refused. `importResponse` then says so, and `run` is the
  active import.
- If a client stops waiting, the import goes on. Check its status before starting another.

`rows` and `start` import a part of the rows. Such an import never moves the checkpoint, and after
`clean=true` it asks for a rebuild. `debug=true` shows up to `rows` documents (10 by default, at most
1000) in the response and does not touch the index.

## Permissions

With Solr's authorization plugin, `status` needs `read`, `show-config` needs `config-read`, imports,
previews and `abort` need `update`, and `reload-config` needs `config-edit`. The Dataimport screen also
needs `config-read` to find the handlers. `integration-tests/secured/security.json` is an example.

The demo itself has no logins and listens only on this computer. Without logins, anyone who can reach
Solr can start an import. Set `allowGet` to `false` in the handler's defaults once every job uses POST,
so that a link cannot start one.

`show-config` hides values that look like passwords. It cannot recognize a secret inside a script.

## Custom transformers and scripts

Put the JARs in `/opt/solr/lib` or the core's `lib` folder. Classes built for Solr 8 load without a
rebuild unless they use other Solr APIs that have changed. They and the scripts run with the full
rights of the Solr process, so install only code you trust.

Outside Solr, scripts, custom classes and `HTMLStripTransformer` also need the `solr-core` JAR and its
dependencies on the classpath.

## Differences from Solr 8

- A failed or aborted import is not rolled back, because Solr's rollback would also discard other
  clients' updates. The status says when documents may have been left behind.
- `debug=true` never writes to the index, and `verbose` is ignored.
- `dataConfig`, and any other `config` file name, are refused in requests.
- Responses add `run` (an id and an outcome of `running`, `completed`, `failed`, `cancelled` or
  `interrupted`), `entities`, `checkpoints` and `rebuildRequired`.
