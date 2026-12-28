# Try the demo in Solr's Admin UI

The demo is a made-up bookshop with two imports. Each has its own core, so one never deletes the
documents of the other.

| Core | Import file | Reads | One document is |
| --- | --- | --- | --- |
| `shop` | [books.xml](dih/books.xml) | MySQL, with the people of each book. [books.delta.xml](dih/books.delta.xml) adds deltas. | a book |
| `sales` | [sales.xml](dih/sales.xml) | A CSV file. Four cached lookups add the edition, genres, branch and region from MySQL. | a sale |

## Start it

Needs Docker with Compose, and Java 21 for the first line. Run these in the repository's main folder.

```
./mvnw package -DskipTests
docker compose -f demo/compose.yaml up -d --build --wait
```

This is the small demo, with a few rows, on http://localhost:8983/solr. The large one has 10 million
books and 10 million sales, on http://localhost:8985/solr. Both can run at the same time:

```
docker compose -f demo/compose.yaml -f demo/million/compose.yaml up -d --build --wait
```

The large demo needs about 6 GB of memory for Docker and 15 GB of free disk, including the images. The data
itself takes about 6 GB: 3 GB in MySQL, 0.5 GB for the CSV file and 2 GB in Solr. On a test machine with 4
processors, making the data took 2 minutes, the import of `shop` 2.5 minutes, and the import of `sales`
4.5 minutes. The first command that starts it makes the data, and both cores are empty until you import.

## Run an import

1. Open [the Dataimport screen of `sales`](http://localhost:8983/solr/#/sales/dataimport), or
   [of `shop`](http://localhost:8983/solr/#/shop/dataimport). Use port 8985 for the large demo.
2. Keep `full-import`, tick **Clean** and start it. The screen shows the progress and can abort it.
3. For `shop`, choose `delta-import` to bring in only what changed since the last import.

An import on `sales` reads the CSV file and all lookup tables again. It has no delta, because a file does
not say which lines are new.

## Look at the documents

Open **Query** in the menu of the core, for example for
[`sales`](http://localhost:8983/solr/#/sales/query), and try these in the `q` field:

| `q` | Finds |
| --- | --- |
| `*:*` | everything |
| `title:harbour` | sales of books with this word in the title, which came from MySQL |
| `genre:sea AND region:North` | sales by two looked-up fields |
| `note:wrapped` | sales by a cell of the CSV file |
| `quantity:[2 TO *]` | sales of two or more copies |

These words are from the small demo. In the large one, try `genre:mystery AND region:North`, `branch:B7`
or `id:SALE_5000000` in `sales`, and `slug:book-5000000` in `shop`.

## Change something and import again

- **A sale:** edit [csv/sales.csv](csv/sales.csv) and run the import of `sales` again.
- **A lookup:** change it in MySQL and import again. Every sale of that branch gets the new city:

  ```
  docker compose -f demo/compose.yaml exec mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" shop'
  UPDATE branch SET city = 'Bristol' WHERE code = 'BATH';
  ```

- **A book:** change it, and then run `delta-import` on `shop`:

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
