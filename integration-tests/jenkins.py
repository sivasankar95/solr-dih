#!/usr/bin/env python3
"""Checks the three Jenkins modes, runs by ID, previews and limits against the running demo."""
import json
import os
import subprocess
import time
import urllib.error
import urllib.request

from demo import (ROOT, SOLR, check, completes, cutoff, delta, dih, docs, lock, restore, sql, update,
                  wait_until_blocked)

URL = f"{SOLR}/shop/dataimport-books"


def job(mode, command, *options, **env):
    """Starts the sample Jenkins script."""
    return subprocess.Popen([str(ROOT / "demo/jenkins/dih-import.sh"), mode, URL, command, *options],
                            env={**os.environ, "POLL_SECONDS": "1", **env}, text=True,
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE)


def ends(name, code, process):
    out, err = process.communicate(timeout=90)
    check(name, code, process.returncode)
    return out + err


def get(query):
    with urllib.request.urlopen(f"{URL}?{query}", timeout=60) as r:
        return r.read().decode()


def refused(name, code, query):
    try:
        get(query)
        check(name, code, 200)
    except urllib.error.HTTPError as e:
        check(name, code, e.code)


def wait_idle():
    while dih("status")["status"] == "busy":
        time.sleep(0.3)


def modes():
    for command in ("full-import", "delta-import"):
        ends(f"trigger {command}", 0, job("trigger", command))
        wait_idle()
        check("it ran after the client had left", "completed", dih("status")["run"]["outcome"])
        ends(f"poll {command}", 0, job("poll", command))
        ends(f"wait for {command}", 0, job("wait", command))
    for mode in ("poll", "wait"):
        out = ends(f"{mode} reports a failure", 1, job(mode, "full-import", "entity=missing"))
        check("with its reason", True, "Unknown entity" in out)

    # An old job that only uses the address and the Solr 8 fields.
    old = json.loads(get("command=delta-import&wt=json"))
    check("a GET request answers at once", ("delta-import", ""), (old["command"], old["importResponse"]))
    wait_idle()
    old = json.loads(get("command=status&wt=json"))
    check("the Solr 8 fields say it is done", ("idle", True),
          (old["status"], old["statusMessages"][""].startswith("Indexing completed")))
    xml = get("command=status&wt=xml")
    check("XML answers have the same fields", True,
          all(f'name="{f}"' in xml for f in ("command", "status", "importResponse", "statusMessages")))


def one_run_at_a_time():
    locked = lock(8)
    poll = job("poll", "full-import")
    wait_until_blocked()
    first = dih("status")["run"]["id"]
    out = ends("a second job is told that Solr is busy", 2, job("wait", "delta-import"))
    check("and which run is active", True, first in out)
    dih("abort", run=first)
    out = ends("the first job sees that it was cancelled", 1, poll)
    check("and says so", True, "cancelled" in out)
    locked.wait()

    second = dih("full-import", synchronous="true")["run"]["id"]
    check("a later run does not hide the first result", "cancelled",
          dih("status", run=first)["run"]["outcome"])
    check("nor its own", "completed", dih("status", run=second)["run"]["outcome"])
    refused("an unknown run is an error", 404, "command=status&run=nonsense")

    locked = lock(6)
    out = ends("a client that stops waiting", 3, job("wait", "delta-import", MAX_SECONDS="2"))
    check("its import is still running", "running", dih("status")["run"]["outcome"])
    active = dih("status")["run"]["id"]
    dih("abort", run=second)
    check("aborting an old run leaves it alone", "running", dih("status")["run"]["outcome"])
    locked.wait()
    wait_idle()
    check("it completes without the client", (active, "completed"),
          tuple(dih("status")["run"][k] for k in ("id", "outcome")))


def previews_and_limits():
    before, saved = docs(), cutoff()
    latest = dih("status")["run"]["id"]
    update("book", 44, "title = 'Preview'")
    r = dih("full-import", debug="true", rows="2", start="1", clean="true")
    completes("a preview", r)
    check("shows the requested documents", ["BOOK_43", "BOOK_44"],
          [d["id"] for d in r["documents"]])
    r = delta(debug="true")
    check("a delta preview shows the change", ["Preview"], [d["title"] for d in r["documents"]])
    check("previews leave the index, checkpoint and last run alone", (before, saved, latest),
          (docs(), cutoff(), dih("status")["run"]["id"]))
    refused("a preview cannot commit", 400, "command=full-import&debug=true&commit=true")
    refused("a preview is limited", 400, "command=full-import&debug=true&rows=5000")
    completes("the delta after the previews", delta())
    check("still finds the change", "Preview", docs()["BOOK_44"]["title"])

    completes("a limited clean import", dih("full-import", synchronous="true", rows="1"))
    check("writes only those rows", ["BOOK_42"], sorted(docs()))
    check("and asks for a rebuild", ["book"], dih("status")["rebuildRequired"])


def configuration():
    xml = get("command=show-config")
    check("the configuration is shown as XML", True, xml.startswith("<?xml") and "<entity" in xml)
    check("the command cannot come from a JSON body", "status", json.loads(urllib.request.urlopen(
        urllib.request.Request(URL, b'{"params": {"command": "full-import"}}',
                               {"Content-Type": "application/json"})).read())["command"])
    dih("reload-config")


if __name__ == "__main__":
    modes()
    one_run_at_a_time()
    previews_and_limits()
    configuration()
    restore()
    print("All Jenkins checks passed")
