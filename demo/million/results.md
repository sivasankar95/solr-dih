# 10,000,000-row demonstration: results

Written by `demo/million/run.py` on 2026-12-28. These are measurements on one
machine, where MySQL, Solr and the checks shared the processor. They are not a production forecast.

- 4 processors Intel(R) Xeon(R) Processor @ 2.30GHz (x86_64), Linux
- mysql:8.4, image sha256:40cbe63f35f4
- shop-solr:dev, image sha256:0bf8ebf87dbe
- Solr: 2 GB memory limit, 1 GB heap. MySQL: 2 GB memory limit, 1 GB buffer pool.
- 10,000,000 rows, loaded in 53 seconds
- Rows are streamed (`batchSize="-1"`). Deltas read 500 keys at a time, with 120 seconds of overlap.

## Imports

Times in seconds. "Rows read" is what MySQL examined, including lookups of people. "Search"
is the median, 95th percentile and slowest search in milliseconds while the import ran.

| Import | Documents | Deleted | Rows read | Find changes | Read and write | Commit | Total | Documents per second | Search |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Full import 1 | 2,500,000 | 0 | 9,575,001 | 0.00 | 40.97 | 0.29 | 41.26 | 60,587 | 3 / 13 / 94 |
| Full import 2 | 2,500,000 | 0 | 9,575,001 | 0.00 | 38.03 | 0.42 | 38.46 | 65,009 | 3 / 12 / 142 |
| Full import 3 | 2,500,000 | 0 | 9,575,001 | 0.00 | 39.25 | 0.55 | 39.81 | 62,801 | 3 / 12 / 192 |
| Delta: 375 changes, 20 removals | 375 | 20 | 2,295 | 0.02 | 0.01 | 0.04 | 0.09 | 4,412 | 2 / 3 / 5 |
| Delta again after the crash | 380 | 15 | 2,310 | 0.36 | 0.19 | 0.10 | 0.66 | 579 | 6 / 79 / 79 |
| Delta without new changes | 380 | 15 | 2,310 | 0.02 | 0.04 | 0.03 | 0.10 | 3,878 | 4 / 10 / 10 |
| Full import into shop_verify | 2,500,085 | 0 | 9,575,157 | 0.00 | 42.09 | 0.62 | 42.72 | 58,520 | 4 / 12 / 161 |

New documents can be found when the commit ends. The last two deltas repeat earlier changes, because
those are inside the overlap. That is harmless: each document is replaced by the same one.

The Java client imported the same documents in 50.8 seconds, including its start.

Peak memory after three full imports and the first delta: Solr container 2,048 MB (heap
in use at the end 602 MB), MySQL container 1,867 MB. Container figures include
the file cache.

## How MySQL finds the changes

| Table | Access | Index | Rows expected |
| --- | --- | --- | --- |
| b | range | idx_updated | 320 |
| p | range | idx_updated | 75 |
| b | ref | idx_author | 1 |
| p | range | idx_updated | 75 |
| b | ref | idx_illustrator | 1 |
| p | range | idx_updated | 75 |
| b | ref | idx_narrator | 1 |

## Checks that passed

- MySQL holds four rows for each book
- Full import 1 completes (wait)
- Full import 2 completes (wait)
- Full import 3 completes (wait)
- 2,500,000 documents
- every field of every document matches MySQL
- the chosen people have books
- Delta: 375 changes, 20 removals completes (poll)
- it writes and removes exactly the changed documents
- 2,500,080 documents
- every field matches MySQL after the delta
- the 25 illustrators are gone
- and their 25 books are still there
- the delta is still running when Solr is killed
- after the restart, the import is reported as interrupted
- Delta again after the crash completes (poll)
- 2,500,085 documents
- Delta without new changes completes (trigger)
- a delta without new changes leaves every document as it was
- no query for changes reads the whole table
- Full import into shop_verify completes (wait)
- the core matches a fresh full import in another core
- the Java client writes the same documents
- and all of them match MySQL
