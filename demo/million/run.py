#!/usr/bin/env python3
"""The database import with ten million documents: imports, checks every document, and measures.

Start the demo first (see compose.yaml here). It changes rows, so for the exact expected counts it
needs freshly loaded data: docker compose -f demo/compose.yaml -f demo/million/compose.yaml down -v
The core shop stays filled. The two cores for comparison are emptied at the end.
Writes results.md next to this file, or to the path given as the argument.
"""
import concurrent.futures
import hashlib
import json
import os
import pathlib
import platform
import shutil
import statistics
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
import urllib.request

HERE = pathlib.Path(__file__).resolve().parent
DEMO = HERE.parent
SOLR = f"http://localhost:{os.environ.get('MILLION_PORT', 8985)}/solr"
COMPOSE = ["docker", "compose", "-f", str(DEMO / "compose.yaml"), "-f", str(HERE / "compose.yaml")]
FIELDS = ["id", "title", "slug", "author", "illustrator", "narrator", "copies_sold"]
report = []


def compose(*args, stdin=None, env=None):
    r = subprocess.run([*COMPOSE, *args], input=stdin, text=True, capture_output=True,
                       env={**os.environ, **(env or {})})
    if r.returncode:
        sys.exit(f"docker compose {args} failed: {r.stderr}")
    return r.stdout


def sql(text):
    return compose("exec", "-T", "mysql", "sh", "-c",
                   'exec mysql -N -uroot -p"$MYSQL_ROOT_PASSWORD" shop',
                   stdin="SET NAMES utf8mb4;" + text)


def get(path, **params):
    with urllib.request.urlopen(f"{SOLR}/{path}?{urllib.parse.urlencode(params)}", timeout=900) as r:
        return json.load(r)


def check(name, expected, actual):
    if expected != actual:
        sys.exit(f"FAIL  {name}\n  expected: {str(expected)[:1000]}\n  actual:   {str(actual)[:1000]}")
    print(f"ok    {name}", flush=True)
    report.append(f"- {name}")


def count(kind="book"):
    return get("shop/select", q=f"doc_type:{kind}", rows=0)["response"]["numFound"]


PART = 100_000  # documents are compared in groups of this many IDs


def add_up(documents):
    """The number of documents and the sum of their digests, for each group of IDs. Equal sums mean
    equal documents, in any order, and need little memory for millions of them."""
    out = {}
    for d in documents:
        text = json.dumps(d, sort_keys=True).encode()
        group = out.setdefault(int(d["id"][5:]) // PART, [0, 0])
        group[0] += 1
        group[1] += int.from_bytes(hashlib.blake2b(text, digest_size=16).digest())
    return out


def merge(parts):
    out = {}
    for part in parts:
        for group, (n, total) in part.items():
            have = out.setdefault(group, [0, 0])
            have[0] += n
            have[1] += total
    return out


def solr_part(core, digit):
    """The documents whose number starts with this digit."""
    def read():
        cursor = "*"
        while True:
            r = get(f"{core}/select", q="{!prefix f=id}BOOK_" + digit, rows=20000, sort="id asc",
                    cursorMark=cursor)
            for d in r["response"]["docs"]:
                yield {k: v for k, v in d.items() if k != "_version_"}
            if r["nextCursorMark"] == cursor:
                return
            cursor = r["nextCursorMark"]
    return add_up(read())


def mysql_part(low, high):
    """What Solr should hold. Uses joins, unlike the XML, so that both cannot share a mistake."""
    query = f"""SELECT JSON_ARRAY(CONCAT('BOOK_', b.id), b.title, b.slug, a.name, i.name, n.name,
             b.copies_sold)
        FROM book b
        LEFT JOIN person a ON a.id = b.author_id AND a.listed = 1
        LEFT JOIN person i ON i.id = b.illustrator_id AND i.listed = 1
        LEFT JOIN person n ON n.id = b.narrator_id AND n.listed = 1
       WHERE b.in_print = 1 AND b.id >= {low} AND b.id < {high}"""
    client = subprocess.Popen(
        [*COMPOSE, "exec", "-T", "mysql", "sh", "-c", 'exec mysql -N --quick -uroot'
         ' -p"$MYSQL_ROOT_PASSWORD" --default-character-set=utf8mb4 "$MYSQL_DATABASE" -e "$0"', query],
        text=True, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)

    def read():
        for line in client.stdout:
            values = json.loads(line.replace("\\\\", "\\"))
            d = {k: v for k, v in zip(FIELDS, values) if v is not None}
            yield {**d, "doc_type": "book", "catalogue": "Example"}
    out = add_up(read())
    if client.wait():
        sys.exit("Reading the expected documents from MySQL failed")
    return out


def in_solr(core):
    with concurrent.futures.ProcessPoolExecutor(4) as pool:
        return merge(pool.map(solr_part, [core] * 9, "123456789"))


def in_mysql():
    step = 1_250_000
    lows = [*range(0, 10_000_001, step), 40_000_000]  # new books start at 40 million
    with concurrent.futures.ProcessPoolExecutor(4) as pool:
        return merge(pool.map(mysql_part, lows, [low + step for low in lows]))


def same(name, a, b):
    """Compares results of in_solr and in_mysql."""
    wrong = sorted(k * PART for k in a.keys() | b.keys() if a.get(k) != b.get(k))
    check(name, [], wrong)


def examined():
    """Rows that MySQL read for the import account."""
    return int(sql("SELECT SUM(SUM_ROWS_EXAMINED) FROM"
                   " performance_schema.events_statements_summary_by_user_by_event_name"
                   " WHERE user = 'solr_reader'"))


class Queries(threading.Thread):
    """Searches all the time while an import runs, as visitors would."""

    def __init__(self, handler):
        super().__init__(daemon=True)
        self.query = "id:SALE_{}" if handler == "sales" else "slug:book-{}"
        self.times, self.stop = [], threading.Event()

    def run(self):
        n = 0
        while not self.stop.wait(0.05):
            n += 1
            start = time.perf_counter()
            get("shop/select", q=self.query.format(n * 37 % 10000 + 1), rows=10)
            self.times.append((time.perf_counter() - start) * 1000)

    def result(self):
        self.stop.set()
        self.join()
        t = sorted(self.times)
        if len(t) < 5:
            return "-"
        return f"{statistics.median(t):.0f} / {t[int(len(t) * 0.95)]:.0f} / {t[-1]:.0f}"


runs = []


def jenkins(name, mode, command, *options, core="shop", handler="books"):
    """Runs an import with the sample Jenkins script, and measures it."""
    before, queries = examined(), Queries(handler)
    queries.start()
    path = f"{core}/dataimport-{handler}"
    r = subprocess.run([str(DEMO / "jenkins/dih-import.sh"), mode, f"{SOLR}/{path}", command, *options],
                       capture_output=True, text=True, env={**os.environ, "POLL_SECONDS": "1"})
    if r.returncode:
        sys.exit(f"{name}: {r.stdout}{r.stderr}")
    while (s := get(path))["status"] == "busy":
        time.sleep(0.2)
    check(f"{name} completes ({mode})", "completed", s["run"]["outcome"])
    ms, m = s["run"]["milliseconds"], s["statusMessages"]
    docs = int(m["Total Documents Processed"])
    runs.append([name, f"{docs:,}", m[""].split("Deleted ")[1].split()[0],
                 f"{examined() - before:,}", *(f"{ms.get(k, 0) / 1000:.2f}" for k in
                                               ("findChanges", "readAndWrite", "commit", "total")),
                 f"{docs / max(ms['total'], 1) * 1000:,.0f}", queries.result()])
    return s


def memory(service):
    # The second file is where older kernels keep the same number.
    return int(compose("exec", "-T", service, "sh", "-c", "cat /sys/fs/cgroup/memory.peak"
                       " /sys/fs/cgroup/memory/memory.max_usage_in_bytes 2>/dev/null || true")) / 2**20


def heap():
    text = urllib.request.urlopen(f"{SOLR}/admin/metrics?wt=prometheus").read().decode()
    used = [float(line.split()[-1]) for line in text.splitlines()
            if line.startswith("jvm_memory_used_bytes") and 'type="heap"' in line]
    return sum(used) / 2**20


def touch(table, ids, change):
    sql(f"UPDATE {table} SET {change}, updated_at = UTC_TIMESTAMP() WHERE id IN ({ids})")


def interrupted_delta():
    """Runs the delta slowly, stops Solr after it has written some documents, and starts it again."""
    with tempfile.TemporaryDirectory(dir=DEMO / "million") as folder:
        shutil.copytree(DEMO / "cores", folder, dirs_exist_ok=True)
        rules = pathlib.Path(folder) / "shop/conf/books.delta.xml"
        text = rules.read_text()
        assert text.count("(${dih.keys})</rows>") == 1 and text.count("overlapSeconds=") == 1
        rules.write_text(text.replace("(${dih.keys})</rows>", "(${dih.keys}) AND SLEEP(0.1) = 0</rows>")
                         .replace("overlapSeconds=", 'batchSize="20" overlapSeconds='))
        os.chmod(folder, 0o755)
        compose("up", "-d", "--wait", "solr", env={"CORES_DIR": folder})
        get("shop/dataimport-books", command="delta-import")
        while (s := get("shop/dataimport-books"))["status"] == "busy":
            if int(s["statusMessages"]["Total Documents Processed"]) >= 2:
                break
            time.sleep(0.05)
        check("the delta is still running when Solr is killed", "busy", s["status"])
        compose("kill", "solr")
    compose("up", "-d", "--wait", "solr")
    check("after the restart, the import is reported as interrupted", "interrupted",
          get("shop/dataimport-books")["run"]["outcome"])


def plans(since):
    rules = (DEMO / "cores/shop/conf/books.delta.xml").read_text()
    query = rules.split("<changedKeys><![CDATA[")[1].split("]]>")[0]
    query = query.replace("${dih.since}", since).replace("${dih.cutoff}", "2100-01-01 00:00:00")
    plan = sql("EXPLAIN FORMAT=TRADITIONAL " + query)
    rows = [line.split("\t") for line in plan.splitlines()]
    check("no query for changes reads the whole table", [],
          [r for r in rows if r[2] in ("b", "p") and r[4] in ("ALL", "index")])
    return ["| Table | Access | Index | Rows expected |", "| --- | --- | --- | --- |",
            *(f"| {r[2]} | {r[4]} | {r[6]} | {r[9]} |" for r in rows if r[2] in ("b", "p"))]


def machine():
    """Describes the computer and the containers, for the results."""
    images = compose("images", "--format", "json")
    names = "\n".join(f"- {i['Repository']}:{i['Tag']}, image {i['ID'][:19]}"
                      for i in {i["ID"]: i for i in json.loads(images)}.values())
    cpu = next((line.split(":")[1].strip() for line in open("/proc/cpuinfo")
                if line.startswith("model name")), "") if os.path.exists("/proc/cpuinfo") else ""
    return f"""- {os.cpu_count()} processors {cpu} ({platform.machine()}), {platform.system()}
{names}
- Solr: 2 GB memory limit, 1 GB heap. MySQL: 2 GB memory limit, 1 GB buffer pool."""


def main():
    books, seconds = map(int, sql("SELECT books, seconds FROM seed_done").split())
    if books < 1000:
        sys.exit("The checks need at least BOOKS=1000")
    people = int(sql("SELECT COUNT(*) FROM person"))
    check(f"MySQL holds {books:,} books", books, int(sql("SELECT COUNT(*) FROM book")))

    for n in (1, 2):
        jenkins(f"Full import {n}", "wait", "full-import")
    check(f"{books:,} documents", books, count())
    same("every field of every document matches MySQL", in_mysql(), in_solr("shop"))

    # Different changes of books and people. A change of a person reaches all books of that person.
    authors, illustrators = (sql(f"SELECT id FROM person WHERE listed = 1 AND id > {low} ORDER BY id"
                                 f" LIMIT {n}").split() for low, n in ((10_000_050, 5), (20_000_060, 3)))
    began = sql("SELECT UTC_TIMESTAMP()").strip()
    sql("INSERT INTO book SELECT 40000000 + id, CONCAT('New ', id), CONCAT('new-', id), 1, 1,"
        " NULL, NULL, NULL, UTC_TIMESTAMP() FROM book WHERE id BETWEEN 2 AND 101")
    touch("book", ",".join(map(str, range(102, 302))), "title = CONCAT(title, ' edited')")
    touch("person", ",".join(authors), "name = CONCAT(name, ' edited')")
    touch("person", ",".join(illustrators), "listed = 0")
    touch("book", ",".join(map(str, range(801, 821))), "in_print = 0")
    time.sleep(1.1)
    written, gone = sql(f"SELECT SUM(in_print = 1), SUM(in_print = 0) FROM book WHERE updated_at >= '{began}'"
                        f" OR author_id IN ({','.join(authors)})"
                        f" OR illustrator_id IN ({','.join(illustrators)})").split()
    check("the changed people have many books", True, int(written) > 400)
    since = get("shop/dataimport-books")["checkpoints"]["book.cutoff"]
    s = jenkins("Delta: 300 books, 8 people, 20 removals", "poll", "delta-import")
    check("it writes and removes exactly the books that these changes reach",
          f"Indexing completed. Added/Updated: {written} documents. Deleted {gone} documents.",
          s["statusMessages"][""])
    check(f"{books + 80:,} documents", books + 80, count())
    same("every field matches MySQL after the delta", in_mysql(), in_solr("shop"))
    peak = {s: memory(s) for s in ("solr", "mysql")}
    used = heap()

    touch("book", ",".join(map(str, range(801, 806))), "in_print = 1")
    time.sleep(1.1)
    interrupted_delta()
    jenkins("Delta again after the crash", "poll", "delta-import")
    check(f"{books + 85:,} documents", books + 85, count())
    before = in_solr("shop")
    jenkins("Delta without new changes", "trigger", "delta-import")
    same("a delta without new changes leaves every document as it was", before, in_solr("shop"))
    time.sleep(1)
    table = plans(since)

    jenkins("Full import into shop_verify", "wait", "full-import", core="shop_verify")
    start = time.time()
    compose("run", "--rm", "java-client")
    client = time.time() - start
    same("the core matches a fresh full import in another core", before, in_solr("shop_verify"))
    same("the Java client writes the same documents", before, in_solr("shop_client"))
    same("and all of them match MySQL", in_mysql(), before)
    size = compose("exec", "-T", "solr", "du", "-m", "/var/solr/data/shop/data/index").split()[0]
    stored = compose("exec", "-T", "mysql", "du", "-sm", "/var/lib/mysql").split()[0]
    for core in ("shop_verify", "shop_client"):
        body = urllib.request.Request(f"{SOLR}/{core}/update?commit=true", b'{"delete": {"query": "*:*"}}',
                                      {"Content-Type": "application/json"})
        urllib.request.urlopen(body).close()

    text = f"""# Database import with {books:,} documents: results

Written by `demo/million/run.py` on {time.strftime('%Y-%m-%d')}. These are measurements on one
machine, where MySQL, Solr and the checks shared the processor. They are not a production forecast.

{machine()}
- {books:,} books and {people:,} people, loaded in {seconds} seconds. MySQL's files have {int(stored):,} MB,
  and the index has {int(size):,} MB.
- Rows are streamed (`batchSize="-1"`). Deltas read 500 keys at a time, with 120 seconds of overlap.

## Imports

Times in seconds. "Rows read" is what MySQL examined, including lookups of people. "Search"
is the median, 95th percentile and slowest search in milliseconds while the import ran.

| Import | Documents | Deleted | Rows read | Find changes | Read and write | Commit | Total | Documents per second | Search |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
""" + "\n".join("| " + " | ".join(r) + " |" for r in runs) + f"""

New documents can be found when the commit ends. The last two deltas repeat earlier changes, because
those are inside the overlap. That is harmless: each document is replaced by the same one.

The Java client imported the same documents in {client:.1f} seconds, including its start.

Peak memory after two full imports and the first delta: Solr container {peak['solr']:,.0f} MB (heap
in use at the end {used:,.0f} MB), MySQL container {peak['mysql']:,.0f} MB. Container figures include
the file cache.

## How MySQL finds the changes

""" + "\n".join(table) + """

## Checks that passed

""" + "\n".join(report) + "\n"
    out = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else HERE / "results.md"
    out.write_text(text)
    print(f"All checks passed. Results: {out}")


if __name__ == "__main__":
    main()
