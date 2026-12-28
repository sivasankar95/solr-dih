#!/usr/bin/env python3
"""Checks the import of demo/csv/sales.csv, with its lookups in MySQL, against the running demo."""
from demo import check, completes, dih, docs, sql

LEEDS = {"branch": "LEEDS", "branch_name": "Leeds Arcade", "city": "Leeds", "region": "North"}
YORK = {"branch": "YORK", "branch_name": "York Minster Yard", "city": "York", "region": "North"}
BATH = {"branch": "BATH", "branch_name": "Bath Riverside", "city": "Bath", "region": "South West"}
HARBOUR = {"title": "The Quiet Harbour", "author": "Mira Holt", "genre": ["mystery", "sea"]}
LIBRARY = {"title": "山の図書館", "genre": ["travel"]}
LIGHTS = {"title": "Harbour Lights", "author": "Mira Holt", "genre": ["romance", "sea"]}


def sale(number, edition, sold_at, quantity, amount, *lookups, **more):
    out = {"id": f"SALE_{number}", "kind": "sale", "edition": edition, "sold_at": sold_at,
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


def load():
    return dih("full-import", core="sales", synchronous="true")


if __name__ == "__main__":
    books = docs()
    r = load()
    completes("the CSV import", r, "Indexing completed. Added/Updated: 6 documents. Deleted 0 documents.")
    check("every sale has its cells and what the database adds", {d["id"]: d for d in EXPECTED},
          docs("sales"))
    # The status counts database queries: one for each lookup table, however many lines there are.
    check("each lookup query ran once", "4", r["statusMessages"]["Total Requests made to DataSource"])
    check("the documents of the database import are untouched", books, docs())

    sql("UPDATE branch SET city = 'Bristol' WHERE code = 'BATH'")
    completes("the import after a lookup row changed", load())
    check("reads the lookup tables again", ["Bristol", "Bristol"],
          [docs("sales")[f"SALE_{n}"]["city"] for n in (1002, 1005)])
    sql("UPDATE branch SET city = 'Bath' WHERE code = 'BATH'")
    completes("the lookup row is back", load())
    print("All CSV checks passed")
