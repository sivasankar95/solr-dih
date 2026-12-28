# Database import with 10,000,000 documents: results

Written by `demo/million/run.py` on 2026-12-28. These are measurements on one
machine, where MySQL, Solr and the checks shared the processor. They are not a production forecast.

- 4 processors Intel(R) Xeon(R) Processor @ 2.30GHz (x86_64), Linux
- mysql:8.4, image sha256:40cbe63f35f4
- shop-solr:dev, image sha256:3f3a5fe894dc
- solr:10.1.0, image sha256:d6387388555d
- Solr: 2 GB memory limit, 1 GB heap. MySQL: 2 GB memory limit, 1 GB buffer pool.
- 10,000,000 books and 1,500,000 people, loaded in 117 seconds. MySQL's files have 2,782 MB,
  and the index has 754 MB.
- Rows are streamed (`batchSize="-1"`). Deltas read 500 keys at a time, with 120 seconds of overlap.

## Imports

Times in seconds. "Rows read" is what MySQL examined, including lookups of people. "Search"
is the median, 95th percentile and slowest search in milliseconds while the import ran.

| Import | Documents | Deleted | Rows read | Find changes | Read and write | Commit | Total | Documents per second | Search |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Full import 1 | 10,000,000 | 0 | 38,300,002 | 0.00 | 178.74 | 0.72 | 179.48 | 55,718 | 3 / 13 / 276 |
| Full import 2 | 10,000,000 | 0 | 38,300,002 | 0.00 | 170.80 | 0.49 | 171.30 | 58,377 | 3 / 10 / 227 |
| Delta: 300 books, 8 people, 20 removals | 420 | 20 | 2,272 | 0.02 | 0.01 | 0.25 | 0.29 | 1,463 | 3 / 7 / 7 |
| Delta again after the crash | 425 | 15 | 2,287 | 0.29 | 0.14 | 0.11 | 0.55 | 776 | 6 / 75 / 75 |
| Delta without new changes | 425 | 15 | 2,287 | 0.03 | 0.04 | 0.03 | 0.10 | 4,250 | 4 / 9 / 9 |
| Full import into shop_verify | 10,000,085 | 0 | 38,300,060 | 0.00 | 182.14 | 0.44 | 182.59 | 54,767 | 3 / 14 / 162 |

New documents can be found when the commit ends. The last two deltas repeat earlier changes, because
those are inside the overlap. That is harmless: each document is replaced by the same one.

The Java client imported the same documents in 231.0 seconds, including its start.

Peak memory after two full imports and the first delta: Solr container 2,048 MB (heap
in use at the end 486 MB), MySQL container 2,048 MB. Container figures include
the file cache.

## How MySQL finds the changes

| Table | Access | Index | Rows expected |
| --- | --- | --- | --- |
| b | range | idx_updated | 320 |
| p | range | idx_updated | 8 |
| b | ref | idx_author | 21 |
| p | range | idx_updated | 8 |
| b | ref | idx_illustrator | 22 |
| p | range | idx_updated | 8 |
| b | ref | idx_narrator | 24 |

## Checks that passed

- MySQL holds 10,000,000 books
- Full import 1 completes (wait)
- Full import 2 completes (wait)
- 10,000,000 documents
- every field of every document matches MySQL
- the changed people have many books
- Delta: 300 books, 8 people, 20 removals completes (poll)
- it writes and removes exactly the books that these changes reach
- 10,000,080 documents
- every field matches MySQL after the delta
- the delta is still running when Solr is killed
- after the restart, the import is reported as interrupted
- Delta again after the crash completes (poll)
- 10,000,085 documents
- Delta without new changes completes (trigger)
- a delta without new changes leaves every document as it was
- no query for changes reads the whole table
- Full import into shop_verify completes (wait)
- the core matches a fresh full import in another core
- the Java client writes the same documents
- and all of them match MySQL
