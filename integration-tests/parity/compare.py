#!/usr/bin/env python3
"""Runs every case on Solr 8.11.4 and on this project, and compares documents and status.

Prints one line per case and exits with 1 on a difference that expected-differences.json does not
explain. With --matrix FILE it also writes the results as a Markdown table.
"""
import json
import os
import pathlib
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

HERE = pathlib.Path(__file__).parent
SERVERS = {
    "solr8": f"http://localhost:{os.environ.get('SOLR8_PORT', 8988)}/solr/parity",
    "solr10": f"http://localhost:{os.environ.get('SOLR10_PORT', 8990)}/solr/parity",
}
COUNTS = ["Total Requests made to DataSource", "Total Rows Fetched", "Total Documents Processed",
          "Total Documents Skipped", "Total Changed Documents"]
# Request parameters of the full import in the limit- cases, which copy other cases.
LIMIT = {"start": "1", "rows": "2"}
# Request parameters of the first delta import, for the cases that need any.
NOTHING = "Indexing completed. Added/Updated: 0 documents. Deleted 0 documents."
DELTA = {"delta-clean": {"clean": "true"}, "delta-no-commit": {"commit": "false"}}


def call(url, data=None, kind="application/json"):
    body = data.encode() if data is not None else None
    request = urllib.request.Request(url, body, {"Content-Type": kind} if body else {})
    with urllib.request.urlopen(request, timeout=60) as r:
        return json.load(r)


def clean(doc):
    """Drops internals, and sorts what has no defined order."""
    out = {k: v for k, v in doc.items() if k not in ("_version_", "_root_", "_nest_path_")}
    if "_childDocuments_" in out:
        out["_childDocuments_"] = sorted(map(clean, out["_childDocuments_"]), key=lambda d: d["id"])
    return out


def sql(name):
    with open(HERE / "sql" / name) as f:
        subprocess.run(["docker", "compose", "exec", "-T", "mysql", "mysql", "-uroot", "-pparity",
                        "parity"], cwd=HERE, stdin=f, check=True, stderr=subprocess.DEVNULL)


def run_delta(case):
    """A full import, changes in the database, and two delta imports. The second one shows
    whether the first one saved its time."""
    sql("delta-before.sql")
    steps = {s: {"full": run(base, case)} for s, base in SERVERS.items()}
    time.sleep(1.1)  # last_index_time counts whole seconds
    sql("delta-change.sql")
    time.sleep(1.1)
    for s, base in SERVERS.items():
        steps[s]["delta"] = command(base, case, {"command": "delta-import", **DELTA.get(case, {})})
        time.sleep(1.1)
        steps[s]["again"] = command(base, case, {"command": "delta-import"})
    for result in steps.values():
        result["detail"] = {k: v.pop("detail", None) for k, v in result.items()}
    return steps["solr8"], steps["solr10"]


def run(base, case):
    call(f"{base}/update?commit=true&wt=json", '{"delete": {"query": "*:*"}}')
    call(f"{base}/update?commit=true&wt=json", '[{"id": "seed-a"}, {"id": "seed-b"}]')
    return command(base, case, {"command": "full-import", "clean": "true", "greeting": "hello",
                                **(LIMIT if case.startswith("limit-") else {})})


def command(base, case, params):
    query = urllib.parse.urlencode({**params, "synchronous": "true", "wt": "json"})
    try:
        call(f"{base}/{case}?{query}")
        status = call(f"{base}/{case}?command=status&wt=json")
    except urllib.error.HTTPError as e:
        return {"outcome": f"HTTP {e.code}"}
    messages = status["statusMessages"]
    # Solr 8 gives no result message for a delta import that changes nothing. Here there is one.
    nothing = "" not in messages and "Time taken" in messages
    done = nothing or messages.get("", "").startswith("Indexing completed")
    result = {"outcome": "completed" if done else "failed"}
    if done:
        result["message"] = messages.get("", NOTHING)
        result["counts"] = {k: messages.get(k) for k in COUNTS}
    found = call(f"{base}/select?q=*:*&rows=100&sort=id+asc&wt=json&fl=*,%5Bchild%5D")
    result["documents"] = [clean(d) for d in found["response"]["docs"]]
    if "run" in status:
        result["detail"] = {k: status["run"][k] for k in ("error", "warnings") if k in status["run"]}
    return result


def differences(a, b, path=""):
    if isinstance(a, dict) and isinstance(b, dict):
        return [d for k in sorted(a.keys() | b.keys())
                for d in differences(a.get(k), b.get(k), f"{path}.{k}" if path else k)]
    if isinstance(a, list) and isinstance(b, list) and len(a) == len(b):
        return [d for i, (x, y) in enumerate(zip(a, b)) for d in differences(x, y, f"{path}[{i}]")]
    return [] if a == b else [f"{path}: Solr 8 {json.dumps(a)}, here {json.dumps(b)}"]


def main():
    explained = json.loads((HERE / "expected-differences.json").read_text())
    only = [a for a in sys.argv[1:] if not a.startswith("--") and not a.endswith(".md")]
    rows, bad = [], 0
    for file in sorted((HERE / "cases").glob("*.xml")):
        case = file.stem
        if only and case not in only:
            continue
        if case.startswith("delta-"):
            old, new = run_delta(case)
            old.pop("detail")
        else:
            old, new = (run(SERVERS[s], case) for s in ("solr8", "solr10"))
        detail = new.pop("detail", {})
        found = differences(old, new)
        reason = explained.get(case)
        if case.startswith("delta-") and "bad" not in case and old["again"]["outcome"] == "failed":
            found.append("the case fails on Solr 8, so it compares nothing")
        if not found and not reason:
            result, note = "same", old.get("outcome") or old["delta"]["outcome"]
        elif found and reason:
            result, note = "differs as intended", reason
        else:
            result, bad = "DIFFERENT", bad + 1
            note = "; ".join(found) or "expected a difference, found none"
        rows.append((case, result, note))
        print(f"{result:20} {case}" + (f"\n    {note}\n    {detail}" if result == "DIFFERENT" else ""))
    if "--matrix" in sys.argv:
        out = pathlib.Path(sys.argv[sys.argv.index("--matrix") + 1])
        lines = ["| Case | Result | Outcome or reason |", "| --- | --- | --- |"]
        lines += [f"| `{c}` | {r} | {n} |" for c, r, n in rows]
        out.write_text("\n".join(lines) + "\n")
    print(f"{len(rows)} cases, {bad} unexplained")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
