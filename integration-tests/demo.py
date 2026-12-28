"""Helpers for the checks that run against the demo."""
import json
import os
import pathlib
import subprocess
import sys
import time
import urllib.parse
import urllib.request

ROOT = pathlib.Path(__file__).parent.parent
SOLR = f"http://localhost:{os.environ.get('SOLR_PORT', 8983)}/solr"
COMPOSE = ["docker", "compose", "-f", str(ROOT / "demo/compose.yaml")]
MYSQL = ["exec", "-T", "mysql", "sh", "-c", 'exec mysql -N -uroot -p"$MYSQL_ROOT_PASSWORD" shop']
STATE = "/var/solr/data/shop/data/dih"


def compose(*args, stdin=None):
    r = subprocess.run([*COMPOSE, *args], input=stdin, text=True, capture_output=True)
    if r.returncode:
        sys.exit(f"docker compose {args} failed: {r.stderr}")
    return r.stdout


def sql(text):
    return compose(*MYSQL, stdin="SET NAMES utf8mb4;" + text)


def hold(text):
    """Runs SQL in the background; returns the process."""
    p = subprocess.Popen([*COMPOSE, *MYSQL], stdin=subprocess.PIPE, text=True,
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    p.stdin.write(text)
    p.stdin.close()
    return p


def dih(command, handler="books", **params):
    body = urllib.parse.urlencode({"command": command, "wt": "json", **params}).encode()
    with urllib.request.urlopen(f"{SOLR}/shop/dataimport-{handler}", body, timeout=120) as r:
        return json.load(r)


def delta(**params):
    return dih("delta-import", synchronous="true", **params)


def docs(core="shop", kind="book"):
    with urllib.request.urlopen(f"{SOLR}/{core}/select?q=doc_type:{kind}&rows=1000&wt=json") as r:
        found = json.load(r)["response"]["docs"]
    return {d["id"]: {k: v for k, v in d.items() if k != "_version_"} for d in found}


def check(name, expected, actual):
    if expected != actual:
        sys.exit(f"FAIL  {name}\n  expected: {expected}\n  actual:   {actual}")
    print(f"ok    {name}", flush=True)


def cutoff():
    return dih("status")["checkpoints"].get("book.cutoff")


def matches_rebuild(name):
    compose("run", "--rm", "java-client")
    check(f"{name}: the same as a fresh full rebuild", docs("shop_client"), docs())


def update(table, key, change):
    sql(f"UPDATE {table} SET {change}, updated_at = UTC_TIMESTAMP() WHERE id = {key}")
    time.sleep(1.1)  # the window ends before the current second


def completes(name, r, message=None):
    check(name, ("completed", None), (r["run"]["outcome"], r["run"].get("error")))
    if message:
        check(f"{name}: counts", message, r["statusMessages"][""])


def wait_until_blocked():
    for _ in range(60):
        if "FROM book" in sql("SELECT info FROM information_schema.processlist"
                             " WHERE user = 'solr_reader' AND info IS NOT NULL"):
            return
        time.sleep(0.25)
    sys.exit("The import never reached the locked table")


def lock(seconds):
    """Keeps imports waiting inside their first query."""
    p = hold(f"LOCK TABLES book WRITE; SELECT SLEEP({seconds});")
    time.sleep(1.5)
    return p


def restore():
    sample = (ROOT / "demo/mysql/02-sample.sql").read_text()
    sql("DELETE FROM book; DELETE FROM person;" + sample)
    completes("the sample data is back", dih("full-import", synchronous="true"))
