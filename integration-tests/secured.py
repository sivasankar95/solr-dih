#!/usr/bin/env python3
"""Checks permissions and cleanup defaults. Starts a second Solr next to the running demo."""
import base64
import json
import os
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request

from demo import COMPOSE, ROOT, check, lock, restore, sql, update, wait_until_blocked

FILES = [*COMPOSE, "-f", str(ROOT / "integration-tests/secured/compose.yaml")]
SOLR = f"http://localhost:{os.environ.get('SECURED_PORT', 8984)}/solr/shop"


def call(user, path, data=None, kind="application/x-www-form-urlencoded"):
    """Returns the HTTP code and the answer."""
    login = base64.b64encode(f"{user}:SolrRocks".encode()).decode()
    if isinstance(data, dict):
        data = urllib.parse.urlencode(data)
    request = urllib.request.Request(SOLR + path, data.encode() if data else None,
                                     {"Authorization": f"Basic {login}", "Content-Type": kind})
    try:
        with urllib.request.urlopen(request, timeout=60) as r:
            text = r.read().decode()
            return r.status, json.loads(text) if text.startswith("{") else text
    except urllib.error.HTTPError as e:
        return e.code, None


def permissions():
    for command, allowed in {"status": 200, "show-config": 200, "full-import": 403, "import": 403,
                             "delta-import": 403, "abort": 403, "reload-config": 403}.items():
        check(f"reader: {command}", (allowed, allowed),
              (call("reader", "/dataimport-books", {"command": command})[0],
               call("reader", f"/dataimport-books?command={command}")[0]))
    check("reader: preview", 403, call("reader", "/dataimport-books?command=full-import&debug=true")[0])
    for name, args in {
            "a JSON body": ("/dataimport-books", '{"params": {"command": "full-import"}}', "application/json"),
            "a json parameter": ("/dataimport-books", {"json": '{"params": {"command": "full-import"}}'}),
            "a second command": ("/dataimport-books?command=status&command=full-import",),
    }.items():
        call("reader", *args)
        check(f"reader: {name} starts nothing", None,
              call("reader", "/dataimport-books")[1].get("run"))
    check("admin: full-import", "completed",
          call("admin", "/dataimport-books", {"command": "full-import", "synchronous": "true"})[1]
          ["run"]["outcome"])


def cleanup():
    """Whether a book that MySQL does not have survives each way to start an import. A document of
    another type always must."""
    def survives(handler, **params):
        call("admin", "/update?commit=true",
             '[{"id": "BOOK_OLD", "doc_type": "book"}, {"id": "OTHER_1", "doc_type": "sale"}]',
             "application/json")
        r = call("admin", handler, {"synchronous": "true", **params})[1]
        check("  the import", "completed", r["run"]["outcome"])
        found = [d["id"] for d in call("admin", "/select?q=id:(BOOK_OLD OTHER_1)"
                                       .replace(" ", "+"))[1]["response"]["docs"]]
        check("  keeps the other type", True, "OTHER_1" in found)
        return "BOOK_OLD" in found

    full, inc = {"command": "full-import"}, {"command": "delta-import"}
    check("the default full import cleans", False, survives("/dataimport-books", **full))
    check("clean=false keeps other documents", True, survives("/dataimport-books", **full, clean="false"))
    check("import keeps other documents", True, survives("/dataimport-books", command="import"))
    check("a delta keeps other documents", True, survives("/dataimport-books", **inc))
    check("a handler can keep them by default", True, survives("/dataimport-keep", **full))
    check("a request overrides the handler", False, survives("/dataimport-keep", **full, clean="true"))
    for c in (full, inc):
        check(f"nothing overrides a fixed clean=false: {c['command']}", True,
              survives("/dataimport-solr8", **c, clean="true"))
    check("allowGet=false refuses GET", 403, call("admin", "/dataimport-keep?command=full-import")[0])
    check("but not for status", 200, call("admin", "/dataimport-keep?command=status")[0])


def side_by_side():
    """Handlers with the class name from Solr 8 run next to others, as they did there."""
    locked = lock(6)
    start = {"command": "full-import"}
    first = call("admin", "/dataimport-books", start)[1]
    second = call("admin", "/dataimport-solr8", start)[1]
    check("a Solr 8 handler starts next to another import", ("", ""),
          (first["importResponse"], second["importResponse"]))
    check("but not next to its own", "A command is still running...",
          call("admin", "/dataimport-solr8", start)[1]["importResponse"])
    check("and a new handler still waits its turn", "A command is still running...",
          call("admin", "/dataimport-keep", start)[1]["importResponse"])
    locked.wait()
    for handler in ("/dataimport-books", "/dataimport-solr8"):
        while (r := call("admin", handler)[1])["status"] == "busy":
            time.sleep(0.3)
        check(f"{handler} completed", "completed", r["run"]["outcome"])


def unfinished_clean_import():
    """A handler with the class name from Solr 8 must not commit what a failed clean import left."""
    old = "/dataimport-old"
    full = {"command": "full-import", "clean": "true", "synchronous": "true"}
    delta = {"command": "delta-import", "synchronous": "true"}
    found = lambda: call("admin", "/select?q=doc_type:book&rows=0")[1]["response"]["numFound"]
    check("a Solr 8 handler imports", "completed", call("admin", old, full)[1]["run"]["outcome"])
    check("  all books", 3, found())

    locked = lock(8)
    call("admin", old, {"command": "full-import", "clean": "true"})
    wait_until_blocked()
    # The database ends the query after the import has deleted the old documents.
    for thread in sql("SELECT id FROM information_schema.processlist"
                      " WHERE user = 'solr_reader' AND info IS NOT NULL").split():
        sql(f"KILL {thread}")
    while (r := call("admin", old)[1])["status"] == "busy":
        time.sleep(0.3)
    locked.wait()
    check("its clean import fails halfway", "failed", r["run"]["outcome"])
    check("  searches still find the old documents", 3, found())
    check("  a rebuild is required", ["book"], r.get("rebuildRequired"))
    update("book", 44, "title = title")
    outcome = call("admin", old, delta)[1]["run"]["outcome"]
    check("the next delta is refused, and searches still find the old documents", ("failed", 3),
          (outcome, found()))
    check("a clean full import repairs it", ("completed", 3),
          (call("admin", old, full)[1]["run"]["outcome"], found()))
    check("and deltas work again", "completed", call("admin", old, delta)[1]["run"]["outcome"])


if __name__ == "__main__":
    subprocess.run([*FILES, "up", "-d", "--wait", "solr-secured"], check=True, capture_output=True)
    try:
        permissions()
        cleanup()
        side_by_side()
        unfinished_clean_import()
        subprocess.run(["node", str(ROOT / "integration-tests/admin-ui-reader.cjs")], check=True)
    finally:
        subprocess.run([*FILES, "rm", "-sfv", "solr-secured"], capture_output=True)
    restore()
    print("All permission checks passed")
