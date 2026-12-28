#!/usr/bin/env python3
"""Imports a CSV file of ten million sales, checks the documents, and measures.

Start the demo first (see compose.yaml here). It replaces only the sales in the core shop, and leaves them there.
Writes sales-results.md next to this file, or to the path given as the argument.
"""
import collections
import csv
import json
import pathlib
import subprocess
import sys
import time
import urllib.parse
import urllib.request

from run import COMPOSE, HERE, SOLR, check, compose, count, get, heap, jenkins, machine, memory, report, runs, sql

SAMPLE = 100  # every 100th sale is compared field by field


def table(query):
    return [line.split("\t") for line in sql(query).splitlines()]


def lookups():
    """What each edition and branch adds to a sale. Uses plain queries, unlike the XML."""
    genres = collections.defaultdict(list)
    for book, genre in table("SELECT book_id, genre FROM book_genre ORDER BY genre"):
        genres[book].append(genre)
    editions = {}
    for code, book, form, title, author in table(
            "SELECT e.code, e.book_id, e.format, b.title, IFNULL((SELECT name FROM person p WHERE"
            " p.id = b.author_id AND p.listed = 1), '') FROM edition e, book b WHERE b.id = e.book_id"):
        editions[code] = {"format": form, "title": title, "genre": genres[book],
                          **({"author": author} if author else {})}
    branches = {code: {"branch_name": name, "city": city, "region": region}
                for code, name, city, region in table(
                    "SELECT b.code, b.name, b.city, r.name FROM branch b, region r WHERE r.id = b.region_id")}
    return editions, branches


def expected():
    """Reads the CSV file with Python's own reader: totals of all sales, and some whole documents."""
    editions, branches = lookups()
    totals = {k: collections.defaultdict(lambda: [0, 0]) for k in ("edition", "branch")}
    sample, lines, damaged = {}, 0, 0
    file = subprocess.Popen([*COMPOSE, "exec", "-T", "solr", "cat", "/opt/shop/csv/sales.csv"],
                            stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, text=True, encoding="utf-8")
    rows = csv.reader(file.stdout)
    next(rows)
    for row in rows:
        lines += 1
        if len(row) != 7:
            damaged += 1
            continue
        number, edition, branch, sold_at, quantity, amount, note = row
        for total in (totals["edition"][edition], totals["branch"][branch]):
            total[0] += 1
            total[1] += int(quantity)
        if int(number) % SAMPLE == 0 or edition not in editions and len(sample) < 1000:
            sample[f"SALE_{number}"] = {
                "id": f"SALE_{number}", "doc_type": "sale", "edition": edition, "branch": branch,
                "sold_at": sold_at, "quantity": int(quantity), "amount": float(amount),
                **({"note": note} if note else {}), **editions.get(edition, {}), **branches[branch]}
    if file.wait():
        sys.exit("Reading the CSV file failed")
    looked_up = {k: collections.defaultdict(lambda: [0, 0]) for k in ("genre", "author", "region", "city")}
    for kind, found in (("edition", editions), ("branch", branches)):
        for code, (sales, quantity) in totals[kind].items():
            for field in looked_up:
                values = found.get(code, {}).get(field, [])
                for value in [values] if isinstance(values, str) else values:
                    looked_up[field][value][0] += sales
                    looked_up[field][value][1] += quantity
    return lines, damaged, {**totals, **looked_up}, sample


def in_solr(field):
    """Sales and copies for each value of a field. For doc_type, the number of documents of every type."""
    facet = {"f": {"type": "terms", "field": field, "limit": -1, "facet": {"copies": "sum(quantity)"}}}
    found = get("shop/select", q="*:*" if field == "doc_type" else "doc_type:sale", rows=0, **{"json.facet": json.dumps(facet)})
    return {b["val"]: [b["count"], int(b.get("copies", 0))] for b in found["facets"]["f"]["buckets"]}


def documents(ids):
    out = {}
    for i in range(0, len(ids), 5000):
        body = urllib.parse.urlencode({"q": "{!terms f=id}" + ",".join(ids[i:i + 5000]), "rows": 5000})
        with urllib.request.urlopen(f"{SOLR}/shop/select", body.encode()) as r:
            for d in json.load(r)["response"]["docs"]:
                d.pop("_version_", None)
                out[d["id"]] = d
    return out


def main():
    lines, damaged, totals, sample = expected()
    print(f"      {lines:,} lines in the file, {damaged} of them damaged", flush=True)
    kinds = ("book", "branch")
    jenkins("Import of branches", "wait", "full-import", handler="branches")
    others = {k: in_solr("doc_type").get(k) for k in kinds}
    for n in (1, 2):
        s = jenkins(f"CSV import {n}", "poll", "full-import", handler="sales")
    check("each lookup query ran once", "4", s["statusMessages"]["Total Requests made to DataSource"])
    check(f"{lines - damaged:,} documents, one for each sale", lines - damaged,
          count("sale"))
    check("the documents of the other types are still there", others,
          {k: in_solr("doc_type").get(k) for k in kinds})
    for field, values in totals.items():
        check(f"sales and copies for every {field} match the file and MySQL", dict(values), in_solr(field))
    found = documents(list(sample))
    check(f"every field of {len(sample):,} documents matches the file and MySQL", 0,
          sum(found.get(k) != d for k, d in sample.items()))
    size = compose("exec", "-T", "solr", "sh", "-c",
                   "du -m /opt/shop/csv/sales.csv /var/solr/data/shop/data/index | cut -f1").split()

    text = f"""# CSV import with {lines - damaged:,} documents: results

Written by `demo/million/sales.py` on {time.strftime('%Y-%m-%d')}. These are measurements on one
machine, where MySQL, Solr and the checks shared the processor. They are not a production forecast.

{machine()}
- `sales.csv` has {lines:,} lines, {int(size[0]):,} MB. The index has {int(size[1]):,} MB, with
  {others['book'][0] if others['book'] else 0:,} books and {others['branch'][0]} branches in the same core.
- Four lookup queries fill the caches: {len(table("SELECT code FROM edition")):,} editions,
  {int(table("SELECT COUNT(*) FROM book_genre")[0][0]):,} genres of books,
  {len(table("SELECT code FROM branch")):,} branches and {len(table("SELECT id FROM region"))} regions.

Times in seconds. "Search" is the median, 95th percentile and slowest search in milliseconds while the
import ran.

| Import | Documents | Read and write | Commit | Total | Documents per second | Search |
| --- | --- | --- | --- | --- | --- | --- |
""" + "\n".join(f"| {r[0]} | {r[1]} | {' | '.join(r[5:])} |" for r in runs) + f"""

Peak memory of the Solr container: {memory('solr'):,.0f} MB, which includes the file cache. Heap in use
at the end: {heap():,.0f} MB.

## Checks that passed

""" + "\n".join(report) + "\n"
    out = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else HERE / "sales-results.md"
    out.write_text(text)
    print(f"All checks passed. Results: {out}")


if __name__ == "__main__":
    main()
