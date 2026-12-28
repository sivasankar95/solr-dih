# CSV import with 10,000,000 documents: results

Written by `demo/million/sales.py` on 2026-12-28. These are measurements on one
machine, where MySQL, Solr and the checks shared the processor. They are not a production forecast.

- 4 processors Intel(R) Xeon(R) Processor @ 2.30GHz (x86_64), Linux
- mysql:8.4, image sha256:40cbe63f35f4
- shop-solr:dev, image sha256:92bad8ffb59f
- solr:10.1.0, image sha256:d6387388555d
- Solr: 2 GB memory limit, 1 GB heap. MySQL: 2 GB memory limit, 1 GB buffer pool.
- `sales.csv` has 10,000,010 lines, 496 MB. The index has 947 MB.
- Four lookup queries fill the caches: 50,000 editions,
  50,000 genres of books,
  500 branches and 5 regions.

Times in seconds. "Search" is the median, 95th percentile and slowest search in milliseconds while the
import ran.

| Import | Documents | Read and write | Commit | Total | Documents per second | Search |
| --- | --- | --- | --- | --- | --- | --- |
| CSV import 1 | 10,000,000 | 272.23 | 0.19 | 272.42 | 36,708 | 2 / 5 / 28 |
| CSV import 2 | 10,000,000 | 277.81 | 0.94 | 278.76 | 35,873 | 2 / 5 / 31 |

Peak memory of the Solr container: 2,048 MB, which includes the file cache. Heap in use
at the end: 354 MB.

## Checks that passed

- CSV import 1 completes (poll)
- CSV import 2 completes (poll)
- each lookup query ran once
- 10,000,000 documents, one for each sale
- sales and copies for every edition match the file and MySQL
- sales and copies for every branch match the file and MySQL
- sales and copies for every genre match the file and MySQL
- sales and copies for every author match the file and MySQL
- sales and copies for every region match the file and MySQL
- sales and copies for every city match the file and MySQL
- every field of 100,010 documents matches the file and MySQL
