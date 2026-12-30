# Try the demo in Solr's Admin UI

The demo is a made-up bookshop. Its main core, `shop`, holds three types of documents. The field `doc_type` says
which type a document is, and each type has its own import handler.

| Handler | Import file | Reads | `doc_type` |
| --- | --- | --- | --- |
| `/dataimport-books` | [books.xml](cores/shop/conf/books.xml) | MySQL, with the people of each book. [books.delta.xml](cores/shop/conf/books.delta.xml) adds deltas. | `book` |
| `/dataimport-branches` | [branches.xml](cores/shop/conf/branches.xml) | MySQL, with the region of each branch | `branch` |
| `/dataimport-sales` | [sales.xml](cores/shop/conf/sales.xml) | A CSV file. Four cached lookups add the edition, genres, branch and region from MySQL. | `sale` |

The [schema](cores/shop/conf/schema.xml) has fields that types share: books and sales both have `title` and
`author`, and branches and sales both have `branch`, `branch_name`, `city` and `region`.

Two things keep the types apart. Every ID starts with its type, such as `BOOK_42`. Every import file has a
`preImportDeleteQuery` such as `doc_type:book`, so that **Clean** deletes only its own type. Without that
line, a clean import empties the whole core.

## Several cores, each with its own imports

Every core has its own folder in [cores](cores) with its own `solrconfig.xml`, schema and import files:

| Core | Its import handlers | Use |
| --- | --- | --- |
| [`shop`](cores/shop/conf) | `/dataimport-books`, `/dataimport-branches`, `/dataimport-sales` | the bookshop |
| [`directory`](cores/directory/conf) | `/people`, `/regions` | a second core with other imports |
| [`shop_client`](cores/shop_client/conf) | none | a copy of `shop` for the checks, filled by the Java client |
| [`shop_verify`](cores/shop_verify/conf) | `/dataimport-books` | a copy of `shop` for the checks |

The Dataimport screen shows only the handlers of the core that you selected. It asks Solr for the
`<requestHandler>` entries in that core's `solrconfig.xml` and keeps those whose class is
`io.solrdih.plugin.DihRequestHandler`, or the class name from Solr 8. So a handler can have any name, and
nothing has to be set up in the screen. To add one, put its XML file in the core's `conf` folder, add the
entry to that `solrconfig.xml`, and restart Solr with `docker compose -f demo/compose.yaml restart solr`.

## Start it

Needs Docker with Compose, and Java 21 for the first line. Run these in the repository's main folder.

```
./mvnw package -DskipTests
docker compose -f demo/compose.yaml up -d --build --wait
```

This is the small demo, with a few rows, on http://localhost:8983/solr. The large one has 10 million
books and 10 million sales in the same core, on http://localhost:8985/solr. Both can run at the same time:

```
docker compose -f demo/compose.yaml -f demo/million/compose.yaml up -d --build --wait
```

The large demo needs about 6 GB of memory for Docker and 15 GB of free disk, including the images. The data
itself takes about 6 GB: 3 GB in MySQL, 0.5 GB for the CSV file and 2 GB in Solr. On a test machine with 4
processors, making the data took 2 minutes, the import of books 3 minutes, and the import of sales
5 minutes. The first command that starts it makes the data, and the core is empty until you import.

## Run an import

1. Open [the Dataimport screen](http://localhost:8983/solr/#/shop/dataimport). Use port 8985 for the large
   demo. The handlers of the core are listed on the left. The right side shows the status and the import
   file of the selected one.
2. Choose a handler. The address changes with it, so you can bookmark each one. To see the handlers of
   another core, select that core and then **Dataimport** in its menu.
3. Keep `full-import`, tick **Clean** and start it. The screen shows the progress and can abort it.
   To see a few documents without writing anything, tick **Debug** instead.
4. For `/dataimport-books`, choose `delta-import` to bring in only what changed since the last import.

The handlers of a core take turns: while one imports, another one says that a command is still running.
Sales have no delta, because a file does not say which lines are new. Their import reads the CSV file and
all lookup tables again.

If a clean import fails or is aborted, run it again before you use another handler. Its unfinished changes
become visible with the next commit in the core, also when another handler makes it
([more](../COMPATIBILITY.md#a-clean-full-import-that-does-not-finish)).

## Look at the documents

Open [**Query**](http://localhost:8983/solr/#/shop/query) in the menu of the core, and try these in the `q`
field:

| `q` | Finds |
| --- | --- |
| `*:*` | everything, of all types |
| `doc_type:sale` | one type. It also works in the `fq` field, together with any `q`. |
| `title:harbour` | books and sales with this word in the title |
| `region:North` | branches and sales of one region |
| `doc_type:sale AND genre:sea AND region:North` | sales by two looked-up fields |
| `note:wrapped` | sales by a cell of the CSV file |

To count the documents of each type, tick **facet** and enter `doc_type` in `facet.field`.

These words are from the small demo. In the large one, try `genre:mystery AND region:North`, `branch:B7`,
`id:SALE_5000000` or `slug:book-5000000`.

## Change something and import again

- **An import file:** edit it in `cores/<core>/conf`, and choose **Reload** next to **Configuration**.
- **A sale:** edit [csv/sales.csv](csv/sales.csv) and run `/dataimport-sales` again.
- **A lookup:** change it in MySQL and run `/dataimport-sales` again. Every sale of that branch gets the new
  city. The branch itself gets it from `/dataimport-branches`:

  ```
  docker compose -f demo/compose.yaml exec mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" shop'
  UPDATE branch SET city = 'Bristol' WHERE code = 'BATH';
  ```

- **A book:** change it, and then run `delta-import` on `/dataimport-books`:

  ```
  UPDATE book SET title = 'A New Title', updated_at = UTC_TIMESTAMP() WHERE id = 44;
  ```

For the MySQL of the large demo, add `-f demo/million/compose.yaml` after the first file.

## Stop it, and keep or delete the data

Solr and MySQL run until you stop them. The documents stay after an import, and also after a restart.

| Command, after `docker compose -f demo/compose.yaml` | Effect |
| --- | --- |
| `stop` | Stops everything and keeps all data. `start` continues where you were. |
| `down` | Also removes the containers. The data is kept for the next `up`. |
| `down -v` | Deletes the documents and the database too. The next `up` starts from the beginning. |

The checks in `integration-tests` import, change rows and restart Solr, and at the end they put the sample
data back. Do not run them while you are trying things yourself.
