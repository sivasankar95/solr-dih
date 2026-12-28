# Compatibility with Solr 8.11.4

`integration-tests/parity/run.sh` runs each case below on a real Solr 8.11.4 with its own Data Import
Handler and on this project, from the same XML and the same MySQL and H2 data. It compares every
stored field, the outcome and the status counts. Transformer, function and listener classes in the
cases are compiled against the original Solr 8.11.4 JARs and run here without a rebuild. The database is MySQL
8.4, and Solr 8 uses Connector/J 8.0.28.

The `csv-`, `mixed-` and `procedure-` cases combine features that real import files use together: a CSV file read line by line, a script, cached stored procedures and views, and a data
source name that is not defined.

The `delta-` cases run a full import, change the database, and run two delta imports. The second shows
whether the first saved its time. They use the `legacy` checkpoint setting. The
`limit-` cases repeat other cases with `start=1&rows=2`.

"Same" with the outcome `failed` is not a failed test. The case breaks the import on purpose, and both
versions stop and leave the old documents. [The cases that fail on purpose](#the-cases-that-fail-on-purpose)
says how each one is broken. "Differs as intended" is explained under
[What changes for an existing import](#what-changes-for-an-existing-import).

| Case | Result | Outcome or reason |
| --- | --- | --- |
| `bad-class` | same | failed |
| `bad-script` | same | failed |
| `bad-value` | same | completed |
| `cache-key` | same | completed |
| `cache-old` | differs as intended | Solr 8.11.4 no longer had CachedSqlEntityProcessor. It works here, for XML from older versions. |
| `cache-query` | differs as intended | Without a key, Solr 8 reused the first parent's cached rows for every parent. Here each query has its own rows. |
| `cache-template` | differs as intended | Each time Solr 8 used a cached row again, a template with a field of its own added its value once more, so later documents had a,b,a,b. Here every document has it once. |
| `cache-where` | same | completed |
| `child-docs` | same | completed |
| `child-skip` | differs as intended | After a skipped document, Solr 8 lost the child rows of the next one. Here they are kept. |
| `clob` | same | completed |
| `commands` | same | completed |
| `convert` | same | completed |
| `csv-cache-without-impl` | same | completed |
| `csv-error-abort` | same | failed |
| `csv-error-skip` | same | failed |
| `csv-lines` | same | completed |
| `csv-missing-file` | differs as intended | When the file is missing, Solr 8 with onError="continue" emptied the index and reported success. Here the import fails before it deletes anything. |
| `csv-readings` | same | completed |
| `csv-split-cached` | same | completed |
| `delta-bad-deleted` | same | failed |
| `delta-basic` | same | completed |
| `delta-child-deleted` | same | completed |
| `delta-child` | same | completed |
| `delta-clean` | same | completed |
| `delta-delete-query` | same | completed |
| `delta-fallback` | same | completed |
| `delta-no-commit` | same | completed |
| `delta-none` | same | completed |
| `delta-pk-transformed` | same | completed |
| `delta-root-false` | same | completed |
| `delta-writer` | same | completed |
| `formats` | same | completed |
| `functions` | same | completed |
| `java-context` | same | completed |
| `java-map-child` | differs as intended | After a failed child transformer, Solr 8 mixed the next row into the failed document. Here only the failed document is dropped. |
| `java-map` | same | completed |
| `limit-nested` | same | completed |
| `limit-root-false` | same | completed |
| `limit-transformer` | same | completed |
| `limit-two-roots` | same | completed |
| `listener` | same | completed |
| `mixed-columns` | same | completed |
| `names` | same | completed |
| `nested` | same | completed |
| `number-error-abort` | same | failed |
| `number-error-continue` | same | completed |
| `number-error-skip` | same | failed |
| `percent` | same | completed |
| `post-delete` | same | completed |
| `procedure-none` | same | completed |
| `procedure-results` | same | completed |
| `query-error-abort` | same | failed |
| `query-error-continue` | same | completed |
| `query-error-skip` | same | completed |
| `regex` | same | completed |
| `root-false` | same | completed |
| `script-error` | same | failed |
| `script` | same | completed |
| `two-roots` | same | completed |
| `types` | differs as intended | Solr 8 with Connector/J 8.0.28 refused documents with a DATETIME column in a date field. Here they are indexed. |
| `unknown-variable` | differs as intended | A variable without a period that is not defined made Solr 8 fail. Here it is empty, like every other unknown variable. |
| `zipper-unordered` | same | failed |
| `zipper` | same | completed |

## The cases that fail on purpose

| Case | What is broken |
| --- | --- |
| `bad-class` | The transformer class does not exist. |
| `bad-script` | The XML names a script function that is not defined. |
| `csv-error-abort`, `csv-error-skip` | A CSV row has `yesterday` as its date, so the script throws an error. |
| `delta-bad-deleted` | `deletedPkQuery` is not valid SQL. |
| `number-error-abort`, `number-error-skip` | A price such as `15%` is not a plain number. |
| `query-error-abort` | A child query asks for a column that does not exist. |
| `script-error` | The script uses a value that does not exist. |
| `zipper-unordered` | The two lists of a zipper join are sorted in opposite directions. |

In both versions, `onError="skip"` does not save an import from a script error or a bad number.
`onError="continue"` does.

## What changes for an existing import

The same XML gives the same documents, except where it met one of these. Most were faults in Solr 8,
and an import that depended on the faulty result gives a different, correct one here.

| Case | When it applies | What you see after moving |
| --- | --- | --- |
| `cache-query` | A child entity has `cacheImpl`, its query contains a parent's value, and there is no `cacheKey` | Each parent gets its own child rows. Before, all of them got the first parent's. |
| `cache-template` | A cached child entity splits a `template` value into a multi-valued field | Each value is there once. Before, later documents had repeated values. |
| `child-skip` | A child row sets `$skipDoc` | The next document keeps its child rows. Before, it lost them. |
| `java-map-child` | A transformer of a child entity fails and the document is dropped | Only the failed document is missing. Before, the next row was mixed into it. |
| `csv-missing-file` | The file of a `LineEntityProcessor` is missing and `onError` is `continue` | The import fails and the old documents stay. Before, the index was emptied and the import reported success. A job that ignored this now shows a failure. |
| `types` | A `DATETIME` column goes to a date field | The documents are indexed. Before, they were missing, so the count can go up. |
| `cache-old` | The XML uses `CachedSqlEntityProcessor` | It works. Solr 8.11.4 refused it. |
| `unknown-variable` | A variable without a period, such as `${nope}`, is not defined | It becomes empty text. Before, the import failed, so check such names for spelling mistakes. |

Compare the documents of both versions before you switch, as RUNBOOK.md describes. If an old result was
worked around somewhere else, for example by removing repeated values, that code is no longer needed.

## A clean full import that does not finish

This is the most important difference to plan for. A clean full import first deletes the old documents
and then adds the new ones. Searches keep finding the old ones until a commit.

When such an import failed or was aborted, Solr 8 rolled the index back. Here nothing is rolled back,
because Solr's rollback would also discard updates that other programs sent. The deletions and the
documents read so far stay in the index without a commit, and **the next commit makes that incomplete
index visible to searches**.

- The handler refuses deltas until a clean full import has completed, and shows `rebuildRequired`. This
  also holds for entries with the class name from Solr 8, which let the delta run before.
- It cannot stop a commit by another program or by another handler on the same core.
- Restarting Solr also makes the incomplete index visible, whether Solr was stopped normally or killed,
  because Solr applies uncommitted changes when it stops or starts. Do not restart it to repair a failed
  import.
- So run the clean full import again soon after a failure, and let the job report failures.
  `demo/jenkins/dih-import.sh` ends with an error in that case.
- A job that only runs deltas now fails after such an import, where Solr 8 went on. A clean full import
  repairs it.

## Other intended differences

- A `DATETIME` column works in a date field. With Connector/J 8.0.28, Solr 8 refused such documents.
  In a text field, it has the same text as before, `2026-01-02T03:04:05`.
- By default the last index time is saved only after a commit, not after `commit=false` or a full import
  with `clean=false`. The handler setting `checkpoint=legacy` restores Solr 8's behavior.
- A delta import that changes nothing says so. Solr 8 gave no result message.
- The last index time is in the core's data directory, not in `conf/dataimport.properties`. An existing
  file is not read, so run a clean full import first.
- With the old MySQL driver, `rows` failed unless the data source had `batchSize="-1"`. Here it always works.
- An unknown `dataSource` name gives a warning. As in Solr 8, the data source without a name is used. If
  there is none, the import fails.
- A field that is neither indexed nor stored, such as `rawLine`, is left out of the document. Solr 10.1.0
  itself refuses a document that has a value for one (a `NullPointerException` in `StrField`).
- Problems that Solr 8 only logged, such as refused documents and columns without a schema field, are
  also listed under `run.warnings` in the response.

## Not supported

The import stops before it deletes anything, and names the feature.

| Feature | Note |
| --- | --- |
| Custom `<propertyWriter>` types | `SimplePropertiesWriter` works. Its `directory` and `filename` are ignored. |
| `config` and `dataConfig` parameters | Refused, because they let a request choose the SQL. |
| `debug` with `commit`, and `verbose` output | A preview never writes. Use `rows` for a small real import. |
| `jndiName` | Use `url` and `driver`. |
| Data sources in the handler's `defaults` | Define them in the XML. |
| Entity processors other than `SqlEntityProcessor`, `CachedSqlEntityProcessor` and `LineEntityProcessor` | The scope is JDBC, and files read line by line. |
| Data sources other than `JdbcDataSource` and `FileDataSource`, and custom `cacheImpl` classes | |
| `Context.getEntityProcessor()` in custom code | Throws an error when called. |

## Not verified

- Your own import files, data and transformer JARs. Run the checks in RUNBOOK.md with them.
- Script languages other than JavaScript.
- Custom classes that call Solr or Lucene APIs which changed after Solr 8. They may need a rebuild.
- `encryptKeyFile` is covered by a unit test with a password made by OpenSSL, not by a case above.
