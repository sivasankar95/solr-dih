# Import 10 million records, step by step

At the end of this guide, Solr holds 20,000,500 documents: 10 million books from MySQL, 10 million sales
from a CSV file, and 500 branches from MySQL.

There are two demos. Starting one does not start or fill the other:

| | Small demo | Large demo (this guide) |
| --- | --- | --- |
| Solr | http://localhost:8983/solr | http://localhost:8985/solr |
| Books and sales | 3 and 6 | 10 million of each |
| Command | `docker compose -f demo/compose.yaml …` | `docker compose -f demo/compose.yaml -f demo/million/compose.yaml …` |

**Always use both `-f` files for the large demo.** With only the first one, you are working on the small demo.

The records get into Solr in two separate stages:

```
Step 2, seed:     a script makes the records     ->  MySQL and sales.csv
Step 4, import:   an import handler reads them   ->  Solr
```

After seeding, Solr is still empty. The documents appear when you run the imports.

| Step | What it does | Time |
| --- | --- | --- |
| [1. Build](#1-build) | makes the plugin with Maven | 1 minute |
| [2. Seed the data](#2-seed-the-data) | fills MySQL and writes the CSV file | 2 to 5 minutes |
| [3. Start Solr](#3-start-solr) | starts Solr with empty cores | 1 minute |
| [4. Import](#4-import) | copies the records into Solr | 6 to 10 minutes |
| [5. Check](#5-check-the-result) | counts and searches the documents | |

The times are from a 4-processor test machine and an M2 Pro laptop. The first run also downloads the images.

## Before you start

- Java 21 or later: `java -version`
- Docker with Compose 2.24.4 or later: `docker compose version`
- About 6 GB of memory for Docker (in Docker Desktop: **Settings**, **Resources**) and 15 GB of free disk

Run every command in the main folder of the repository, the one with `mvnw` in it:

```
git clone https://github.com/sivasankar95/solr-dih.git
cd solr-dih
```

## 1. Build

```
./mvnw package -DskipTests
```

It ends with `BUILD SUCCESS`. This only builds the plugin. It starts nothing and makes no data.

## 2. Seed the data

First the books, people and branches in MySQL. This also starts MySQL:

```
docker compose -f demo/compose.yaml -f demo/million/compose.yaml run --rm seed
```

It prints a line for each million books, and ends with a line like this:

```
Loaded 10000000 books and 1500000 people in 117 seconds
```

Then the CSV file with the sales:

```
docker compose -f demo/compose.yaml -f demo/million/compose.yaml run --rm sales-file
```

```
Wrote 10000000 sales, 519 MB
```

To see the seeded rows in MySQL:

```
docker compose -f demo/compose.yaml -f demo/million/compose.yaml exec mysql sh -c 'mysql --default-character-set=utf8mb4 -uroot -p"$MYSQL_ROOT_PASSWORD" shop -e "SELECT COUNT(*) FROM book; SELECT * FROM book LIMIT 3"'
```

You seed only once. The data stays in Docker volumes, and running these commands again prints
`Already loaded` and `Already written`. If you stop a command halfway, run it again: it starts over.

## 3. Start Solr

```
docker compose -f demo/compose.yaml -f demo/million/compose.yaml up -d --build --wait
```

It is ready when the command ends and lists `shop-million-solr-1` as `Healthy`. This command also does step 2
if you skipped it, but then it shows no progress while it makes the data.

Open http://localhost:8985/solr/#/shop/dataimport. The core `shop` is still empty.

## 4. Import

Run the three handlers one after the other. A core runs one import at a time.

| Handler | Reads | Documents | Time |
| --- | --- | --- | --- |
| `/dataimport-branches` | MySQL | 500 | 1 second |
| `/dataimport-books` | MySQL | 10,000,000 | 2 to 3 minutes |
| `/dataimport-sales` | CSV file and MySQL lookups | 10,000,000 | 4 to 5 minutes |

**In the Admin UI:**

1. Open http://localhost:8985/solr/#/shop/dataimport and select a handler on the left.
2. Keep `full-import` and choose **Execute**.
3. The box on the right counts the documents while it runs. Wait until it turns green and says
   `Indexing completed`, and then select the next handler.

**Or in the terminal.** Each command prints nothing while the import runs, and the
counts when it has ended. The Admin UI shows the progress of these imports too:

```
bash demo/jenkins/dih-import.sh poll http://localhost:8985/solr/shop/dataimport-branches full-import
bash demo/jenkins/dih-import.sh poll http://localhost:8985/solr/shop/dataimport-books full-import
bash demo/jenkins/dih-import.sh poll http://localhost:8985/solr/shop/dataimport-sales full-import
```

## 5. Check the result

This counts the documents of each type:

```
curl 'http://localhost:8985/solr/shop/select?q=*:*&rows=0&facet=true&facet.field=doc_type'
```

`numFound` is 20000500, and `doc_type` lists `book` and `sale` with 10000000 each and `branch` with 500.

Then search in [**Query**](http://localhost:8985/solr/#/shop/query). Put one of these in the `q` field:

| `q` | Finds |
| --- | --- |
| `id:BOOK_5000000` | one book |
| `id:SALE_5000000` | one sale, with what the import looked up in MySQL |
| `doc_type:sale AND genre:mystery AND region:North` | sales by two looked-up fields |

The message `Using a password on the command line` from MySQL in these steps is harmless.

## 6. Change a book and import only the change

```
docker compose -f demo/compose.yaml -f demo/million/compose.yaml exec mysql sh -c 'mysql --default-character-set=utf8mb4 -uroot -p"$MYSQL_ROOT_PASSWORD" shop -e "UPDATE book SET title = \"A New Title\", updated_at = UTC_TIMESTAMP() WHERE id = 44"'
```

Wait two seconds, because a delta leaves rows that changed in the current second for the next one:

```
bash demo/jenkins/dih-import.sh poll http://localhost:8985/solr/shop/dataimport-books delta-import
```

The import takes about a second. `id:BOOK_44` now has the new title. In the Admin UI, choose the command
`delta-import` for the same.

## Stop, start again, or start over

| Command, after `docker compose -f demo/compose.yaml -f demo/million/compose.yaml` | Effect |
| --- | --- |
| `stop` | Stops everything and keeps all data. |
| `up -d --wait` | Starts it again. The records and the documents are still there. |
| `down -v` | **Deletes** the seeded data and the documents. Start again at step 2. |

## Try it with fewer records first

Set the sizes in the terminal before step 2, and use the same terminal for all steps:

```
export BOOKS=100000 SALES=100000
```

To go to the full size later, run `down -v` as above, then `unset BOOKS SALES`, and start again at step 2.

## If something does not work

| What you see | What to do |
| --- | --- |
| Solr has no documents | Seeding does not fill Solr. Run the imports in step 4. |
| Only a few documents | You are in the small demo. Use port 8985 and both `-f` files. |
| `no configuration file provided` or `no such file` | Go to the main folder of the repository first. |
| The build of the image fails at `COPY` | Run step 1 first. |
| `port is already allocated` | Another program uses 8985. Put `MILLION_PORT=8986` before the command in step 3, and use that port in the addresses. |
| The import says `A command is still running` | Another import runs in this core. Wait until it has ended. |
| A container ends with code 137, or `no space left on device` | Give Docker more memory or disk. |
| Something else | `docker compose -f demo/compose.yaml -f demo/million/compose.yaml logs --tail 50` shows the last messages of every container. |
