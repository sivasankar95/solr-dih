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

"Same" with the outcome `failed` means that both refuse the import and leave the old documents.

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

## Other intended differences

- A failed or aborted import is not rolled back. See the README.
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
