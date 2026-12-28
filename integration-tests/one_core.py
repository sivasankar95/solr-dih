#!/usr/bin/env python3
"""Checks the imports that share the core shop: books, branches, and sales from a CSV file with lookups
in MySQL. Each has its own handler and must leave the documents of the others alone."""
from demo import check, completes, dih, docs, sql

LEEDS = {"branch": "LEEDS", "branch_name": "Leeds Arcade", "city": "Leeds", "region": "North"}
YORK = {"branch": "YORK", "branch_name": "York Minster Yard", "city": "York", "region": "North"}
BATH = {"branch": "BATH", "branch_name": "Bath Riverside", "city": "Bath", "region": "South West"}
HARBOUR = {"title": "The Quiet Harbour", "author": "Mira Holt", "genre": ["mystery", "sea"]}
LIBRARY = {"title": "山の図書館", "genre": ["travel"]}
LIGHTS = {"title": "Harbour Lights", "author": "Mira Holt", "genre": ["romance", "sea"]}


def sale(number, edition, sold_at, quantity, amount, *lookups, **more):
    out = {"id": f"SALE_{number}", "doc_type": "sale", "edition": edition, "sold_at": sold_at,
           "quantity": quantity, "amount": amount, **more}
    for found in lookups:
        out.update(found)
    return out


EXPECTED = [
    sale(1001, "E42-P", "2026-01-02T10:15:00Z", 2, 17.98, HARBOUR, LEEDS, format="paperback"),
    sale(1002, "E42-H", "2026-01-02T11:40:00Z", 1, 24.5, HARBOUR, BATH, format="hardback",
         note="Gift, wrapped"),
    sale(1003, "E43-P", "2026-01-03T09:05:00Z", 1, 12.0, LIBRARY, LEEDS, format="paperback",
         note='Asked for the "blue" cover'),
    sale(1004, "E44-P", "2026-01-03T16:30:00Z", 3, 29.97, LIGHTS, YORK, format="paperback"),
    sale(1005, "E99-P", "2026-01-04T12:00:00Z", 1, 5.0, BATH, note="Edition not in the database"),
    sale(1006, "E44-P", "2026-01-05T13:20:00Z", 1, 9.99, LIGHTS, format="paperback",
         branch="POPUP", note="Branch not in the database"),
]


BRANCHES = {f"BRANCH_{d['branch']}": {"id": f"BRANCH_{d['branch']}", "doc_type": "branch", **d}
            for d in (LEEDS, YORK, BATH)}


def load(handler):
    return dih("full-import", handler=handler, synchronous="true")


def everything():
    return {kind: docs(kind=kind) for kind in ("book", "branch", "sale")}


if __name__ == "__main__":
    completes("the import of books", load("books"))
    completes("the import of branches", load("branches"), "Indexing completed. Added/Updated: 3 documents. Deleted 0 documents.")
    check("every branch has its region", BRANCHES, docs(kind="branch"))
    r = load("sales")
    completes("the import of sales", r, "Indexing completed. Added/Updated: 6 documents. Deleted 0 documents.")
    check("every sale has its cells and what the database adds", {d["id"]: d for d in EXPECTED},
          docs(kind="sale"))
    # The status counts database queries: one for each lookup table, however many lines there are.
    check("each lookup query ran once", "4", r["statusMessages"]["Total Requests made to DataSource"])

    before = everything()
    check("one core holds all types", [3, 3, 6], [len(d) for d in before.values()])
    for handler in ("books", "branches", "sales"):
        completes(f"a clean import of {handler} again", load(handler))
        check("  leaves every document of every type as it was", before, everything())
    completes("a delta of books", dih("delta-import", synchronous="true"))
    check("  leaves the other types alone", (before["branch"], before["sale"]),
          (docs(kind="branch"), docs(kind="sale")))

    check("a field shared by books and sales finds both", {"book", "sale"},
          {k for k, d in before.items() if any(x.get("author") == "Mira Holt" for x in d.values())})
    check("a field shared by branches and sales finds both", {"branch", "sale"},
          {k for k, d in before.items() if any(x.get("region") == "North" for x in d.values())})

    sql("UPDATE branch SET city = 'Bristol' WHERE code = 'BATH'")
    completes("the import of sales after a lookup row changed", load("sales"))
    check("reads the lookup tables again", ["Bristol", "Bristol"],
          [docs(kind="sale")[f"SALE_{n}"]["city"] for n in (1002, 1005)])
    check("and branches keep the old city until their own import", "Bath",
          docs(kind="branch")["BRANCH_BATH"]["city"])
    sql("UPDATE branch SET city = 'Bath' WHERE code = 'BATH'")
    completes("the lookup row is back", load("sales"))
    print("All checks of the shared core passed")
