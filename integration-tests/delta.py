#!/usr/bin/env python3
"""Checks delta imports, checkpoints and recovery against the running demo.

It changes rows in the demo's MySQL, compares the core with a fresh full rebuild in the other core,
and stops and starts Solr. At the end it puts the sample rows back.
"""
import time

from demo import (ROOT, STATE, check, completes, compose, cutoff, delta, dih, docs, hold, lock,
                  matches_rebuild, restore, sql, update, wait_until_blocked)


def main():
    completes("a clean full import", dih("full-import", synchronous="true"))

    r = delta()
    completes("nothing changed", r)
    check("a delta without changes keeps the checkpoint", r["checkpoints"], dih("status")["checkpoints"])
    before = cutoff()

    update("person", 73, "name = 'M. Holt'")
    completes("a shared author changed", delta(),
              "Indexing completed. Added/Updated: 2 documents. Deleted 1 documents.")  # 45, out of print, too
    check("both books have the new name", ["M. Holt", "M. Holt"],
          [docs()[d]["author"] for d in ("BOOK_42", "BOOK_44")])
    check("the checkpoint moved", True, cutoff() > before)
    update("person", 73, "listed = 0")
    completes("the author is no longer listed", delta())
    check("the name is gone", [False, False],
          ["author" in docs()[d] for d in ("BOOK_42", "BOOK_44")])
    update("book", 42, "in_print = 0")
    completes("a book went out of print", delta())
    check("its document is gone", ["BOOK_43", "BOOK_44"], sorted(docs()))
    matches_rebuild("after removing a book")
    update("book", 42, "in_print = 1, title = 'Back again'")
    sql("INSERT INTO book VALUES (46,'New','new',1,5,NULL,74,75,UTC_TIMESTAMP())")
    update("person", 74, "listed = 1")
    completes("books came back and were added", delta())
    check("the same ID is used again", "Back again", docs()["BOOK_42"]["title"])
    matches_rebuild("after adding books")

    late = hold("START TRANSACTION; UPDATE book SET title = 'Late',"
                " updated_at = UTC_TIMESTAMP() WHERE id = 43; SELECT SLEEP(5); COMMIT;")
    time.sleep(2)
    update("book", 44, "copies_sold = 301")
    completes("a delta during an open transaction", delta())
    check("does not see its change", False, docs()["BOOK_43"]["title"] == "Late")
    late.wait()
    completes("the next delta", delta())
    check("finds the change that was committed late", "Late", docs()["BOOK_43"]["title"])

    before = cutoff()
    update("book", 44, "copies_sold = 302")
    completes("commit=false", delta(commit="false"))
    check("keeps the checkpoint", before, cutoff())
    completes("the delta after commit=false", delta())
    check("the checkpoint moves after a commit", True, cutoff() > before)

    before = cutoff()
    update("book", 44, "copies_sold = 303")
    compose("exec", "-T", "solr", "chmod", "a-w", STATE)
    r = delta()
    compose("exec", "-T", "solr", "chmod", "u+w", STATE)
    check("a checkpoint that cannot be written fails the import", "failed", r["run"]["outcome"])
    check("and stays as it was", before, cutoff())
    completes("the next delta repeats the work", delta())

    # Solr dies in the middle of a clean import. The lock keeps the import inside its first query.
    locked = lock(20)
    run = dih("full-import")["run"]["id"]
    wait_until_blocked()
    compose("kill", "solr")
    locked.wait()
    compose("up", "-d", "--wait", "solr")
    r = dih("status")
    check("after a crash, the lost import is reported", (run, "interrupted"),
          (r["run"]["id"], r["run"]["outcome"]))
    check("and a rebuild is required", ["book"], r["rebuildRequired"])
    check("so a delta is refused", "failed", delta()["run"]["outcome"])
    completes("a clean full import repairs it", dih("full-import", synchronous="true"))
    check("no rebuild is required now", None, dih("status").get("rebuildRequired"))

    saved = dih("status")["checkpoints"]
    compose("restart", "solr")
    compose("up", "-d", "--wait", "solr")
    check("checkpoints survive a restart", saved, dih("status")["checkpoints"])
    update("book", 44, "copies_sold = 304")
    completes("a delta after the restart", delta())
    matches_rebuild("after the restart")

    # With enough rows, the queries that find changes must use indexes.
    numbers = ("(WITH RECURSIVE s(n) AS (SELECT 0 UNION ALL SELECT n + 1 FROM s WHERE n < 199)"
               " SELECT n FROM s)")
    sql(f"INSERT INTO book SELECT 1000 + a.n * 200 + b.n, 'x', 'x', 0, 0, 1000 + b.n, NULL, NULL,"
        f" '2020-01-01' FROM {numbers} a, {numbers} b;"
        f" INSERT INTO person SELECT 1000 + a.n * 200 + b.n, 'x', 0, '2020-01-01'"
        f" FROM {numbers} a, {numbers} b; ANALYZE TABLE book, person;")
    rules = (ROOT / "demo/cores/shop/conf/books.delta.xml").read_text()
    query = rules.split("<changedKeys><![CDATA[")[1].split("]]>")[0]
    query = query.replace("${dih.since}", saved["book.cutoff"]).replace(
        "${dih.cutoff}", "2100-01-01 00:00:00")
    plan = [line.split("\t") for line in sql("EXPLAIN FORMAT=TRADITIONAL " + query).splitlines()]
    scans = [p for p in plan if p[2] in ("b", "p") and p[4] in ("ALL", "index")]
    check("every query for changes uses an index", (7, []), (sum(p[2] in "bp" for p in plan), scans))


if __name__ == "__main__":
    main()
    restore()
    print("All delta checks passed")
