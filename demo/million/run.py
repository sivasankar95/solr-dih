#!/usr/bin/env python3
"""The ten-million-row demonstration: imports, checks every document, and measures.

Start the demo first (see compose.yaml here). It changes rows, so for the exact expected counts it
needs freshly loaded data: docker compose -f demo/compose.yaml -f demo/million/compose.yaml down -v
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


def count(core="shop"):
    return get(f"{core}/select", q="*:*", rows=0)["response"]["numFound"]


def digest(document):
    """Stands for all fields of a document, so that millions of them fit in memory."""
    text = json.dumps(document, sort_keys=True).encode()
    return hashlib.blake2b(text, digest_size=16).digest()


def in_solr(core):
    """A digest of every stored field of every document, except Solr's own."""
    out, cursor = {}, "*"
    while True:
        r = get(f"{core}/select", q="*:*", rows=20000, sort="id asc", cursorMark=cursor)
        for d in r["response"]["docs"]:
            out[d["id"]] = digest({k: v for k, v in d.items() if k != "_version_"})
        if r["nextCursorMark"] == cursor:
            return out
        cursor = r["nextCursorMark"]


def in_mysql():
    """The digests of what Solr should hold. Uses joins, unlike the XML, so that both cannot share a mistake."""
    query = """SELECT JSON_ARRAY(CONCAT('BOOK_', b.id), b.title, b.slug, a.name, i.name, n.name,
             b.copies_sold)
        FROM book b
        LEFT JOIN person a ON a.id = b.author_id AND a.listed = 1
        LEFT JOIN person i ON i.id = b.illustrator_id AND i.listed = 1
        LEFT JOIN person n ON n.id = b.narrator_id AND n.listed = 1
       WHERE b.in_print = 1"""
    client = subprocess.Popen(
        [*COMPOSE, "exec", "-T", "mysql", "sh", "-c", 'exec mysql -N --quick -uroot'
         ' -p"$MYSQL_ROOT_PASSWORD" --default-character-set=utf8mb4 "$MYSQL_DATABASE" -e "$0"', query],
        text=True, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    out = {}
    for line in client.stdout:
        values = json.loads(line.replace("\\\\", "\\"))
        d = {k: v for k, v in zip(FIELDS, values) if v is not None}
        out[values[0]] = digest({**d, "kind": "book", "catalogue": "Example"})
    if client.wait():
        sys.exit("Reading the expected documents from MySQL failed")
    return out


def same(name, a, b):
    wrong = [k for k in a.keys() | b.keys() if a.get(k) != b.get(k)]
    check(name, 0, len(wrong))


def examined():
    """Rows that MySQL read for the import account."""
    return int(sql("SELECT SUM(SUM_ROWS_EXAMINED) FROM"
                   " performance_schema.events_statements_summary_by_user_by_event_name"
                   " WHERE user = 'solr_reader'"))


class Queries(threading.Thread):
    """Searches all the time while an import runs, as visitors would."""

    def __init__(self):
        super().__init__(daemon=True)
        self.times, self.stop = [], threading.Event()

    def run(self):
        n = 0
        while not self.stop.wait(0.05):
            n += 1
            start = time.perf_counter()
            get("shop/select", q=f"slug:book-{n * 37 % 10000 + 1}", rows=10)
            self.times.append((time.perf_counter() - start) * 1000)

    def result(self):
        self.stop.set()
        self.join()
        t = sorted(self.times)
        if len(t) < 5:
            return "-"
        return f"{statistics.median(t):.0f} / {t[int(len(t) * 0.95)]:.0f} / {t[-1]:.0f}"


runs = []


def jenkins(name, mode, command, *options, core="shop"):
    """Runs an import with the sample Jenkins script, and measures it."""
    before, queries = examined(), Queries()
    queries.start()
    url = f"{SOLR}/{core}/dataimport"
    r = subprocess.run([str(DEMO / "jenkins/dih-import.sh"), mode, url, command, *options],
                       capture_output=True, text=True, env={**os.environ, "POLL_SECONDS": "1"})
    if r.returncode:
        sys.exit(f"{name}: {r.stdout}{r.stderr}")
    while (s := get(f"{core}/dataimport"))["status"] == "busy":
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
        shutil.copytree(DEMO / "dih", folder, dirs_exist_ok=True)
        rules = pathlib.Path(folder) / "books.delta.xml"
        text = rules.read_text()
        assert text.count("(${dih.keys})</rows>") == 1 and text.count("overlapSeconds=") == 1
        rules.write_text(text.replace("(${dih.keys})</rows>", "(${dih.keys}) AND SLEEP(0.1) = 0</rows>")
                         .replace("overlapSeconds=", 'batchSize="20" overlapSeconds='))
        os.chmod(folder, 0o755)
        compose("up", "-d", "--wait", "solr", env={"DIH_DIR": folder})
        get("shop/dataimport", command="delta-import")
        while (s := get("shop/dataimport"))["status"] == "busy":
            if int(s["statusMessages"]["Total Documents Processed"]) >= 2:
                break
            time.sleep(0.05)
        check("the delta is still running when Solr is killed", "busy", s["status"])
        compose("kill", "solr")
    compose("up", "-d", "--wait", "solr")
    check("after the restart, the import is reported as interrupted", "interrupted",
          get("shop/dataimport")["run"]["outcome"])


def plans(since):
    rules = (DEMO / "dih/books.delta.xml").read_text()
    query = rules.split("<changedKeys><![CDATA[")[1].split("]]>")[0]
    query = query.replace("${dih.since}", since).replace("${dih.cutoff}", "2100-01-01 00:00:00")
    plan = sql("EXPLAIN FORMAT=TRADITIONAL " + query)
    rows = [line.split("\t") for line in plan.splitlines()]
    check("no query for changes reads the whole table", [],
          [r for r in rows if r[2] in ("b", "p") and r[4] in ("ALL", "index")])
    return ["| Table | Access | Index | Rows expected |", "| --- | --- | --- | --- |",
            *(f"| {r[2]} | {r[4]} | {r[6]} | {r[9]} |" for r in rows if r[2] in ("b", "p"))]


def main():
    books, seconds = map(int, sql("SELECT books, seconds FROM seed_done").split())
    if books < 1000:
        sys.exit("The checks need at least BOOKS=1000")
    check("MySQL holds four rows for each book", books * 4,
          int(sql("SELECT (SELECT COUNT(*) FROM book) + (SELECT COUNT(*) FROM person)")))

    for n in (1, 2, 3):
        jenkins(f"Full import {n}", "wait", "full-import")
    check(f"{books:,} documents", books, count())
    same("every field of every document matches MySQL", in_mysql(), in_solr("shop"))

    # Different books and people for each kind of change. None of these authors is shared.
    pick = {k: sql(f"SELECT p.id FROM person p JOIN book b"
                   f" ON b.{k}_id = p.id WHERE p.listed = 1"
                   f" AND p.id BETWEEN {base + low} AND {base + low + 199} ORDER BY 1 LIMIT {n}").split()
            for k, base, low, n in (("illustrator", 20_000_000, 302, 25),
                                       ("author", 10_000_000, 502, 50))}
    linked = {k: int(sql(f"SELECT COUNT(DISTINCT id) FROM book WHERE {k}_id IN"
                         f" ({','.join(v)})")) for k, v in pick.items()}
    check("the chosen people have books", {"illustrator": 25, "author": 50}, linked)
    sql("INSERT INTO book SELECT 40000000 + id, CONCAT('New ', id),"
        " CONCAT('new-', id), 1, 1, author_id, NULL, NULL, UTC_TIMESTAMP()"
        " FROM book WHERE id BETWEEN 2 AND 101")
    touch("book", ",".join(map(str, range(102, 302))), "title = CONCAT(title, ' edited')")
    touch("person", ",".join(pick["author"]), "name = CONCAT(name, ' edited')")
    touch("person", ",".join(pick["illustrator"]), "listed = 0")
    touch("book", ",".join(map(str, range(801, 821))), "in_print = 0")
    time.sleep(1.1)
    since = get("shop/dataimport")["checkpoints"]["book.cutoff"]
    s = jenkins("Delta: 375 changes, 20 removals", "poll", "delta-import")
    check("it writes and removes exactly the changed documents",
          "Indexing completed. Added/Updated: 375 documents. Deleted 20 documents.",
          s["statusMessages"][""])
    check(f"{books + 80:,} documents", books + 80, count())
    same("every field matches MySQL after the delta", in_mysql(), in_solr("shop"))
    gone = " ".join(f"BOOK_{int(p) - 20_000_000}" for p in pick["illustrator"])
    check("the 25 illustrators are gone", 0,
          get("shop/select", q=f"id:({gone})", fq="illustrator:*", rows=0)
          ["response"]["numFound"])
    check("and their 25 books are still there", 25,
          get("shop/select", q=f"id:({gone})", rows=0)["response"]["numFound"])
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
    with concurrent.futures.ThreadPoolExecutor() as pool:
        verify, java = pool.map(in_solr, ("shop_verify", "shop_client"))
    same("the core matches a fresh full import in another core", before, verify)
    same("the Java client writes the same documents", before, java)
    same("and all of them match MySQL", in_mysql(), before)

    images = compose("images", "--format", "json")
    names = "\n".join(f"- {i['Repository']}:{i['Tag']}, image {i['ID'][:19]}"
                      for i in {i["ID"]: i for i in json.loads(images)}.values())
    cpu = next((line.split(":")[1].strip() for line in open("/proc/cpuinfo")
                if line.startswith("model name")), "") if os.path.exists("/proc/cpuinfo") else ""
    text = f"""# {books * 4:,}-row demonstration: results

Written by `demo/million/run.py` on {time.strftime('%Y-%m-%d')}. These are measurements on one
machine, where MySQL, Solr and the checks shared the processor. They are not a production forecast.

- {os.cpu_count()} processors {cpu} ({platform.machine()}), {platform.system()}
{names}
- Solr: 2 GB memory limit, 1 GB heap. MySQL: 2 GB memory limit, 1 GB buffer pool.
- {books * 4:,} rows, loaded in {seconds} seconds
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

Peak memory after three full imports and the first delta: Solr container {peak['solr']:,.0f} MB (heap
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
