#!/bin/bash
# End-to-end checks against the running demo. Start it first:
#   ./mvnw package && docker compose -f demo/compose.yaml up -d --build --wait
set -euo pipefail
cd "$(dirname "$0")/.."
solr=http://localhost:${SOLR_PORT:-8983}/solr
compose="docker compose -f demo/compose.yaml"

check() { # check <name> <expected> <actual>
  if [ "$2" = "$3" ]; then echo "ok    $1"; else
    echo "FAIL  $1"; echo "  expected: $2"; echo "  actual:   $3"; exit 1
  fi
}
json() { python3 -I -c "import json,sys; d=json.load(sys.stdin); print($1)"; }
docs() {
  curl -fsS "$solr/$1/select?q=doc_type:book&sort=id+asc&rows=100&wt=json" |
    json "json.dumps([{k:v for k,v in x.items() if k!='_version_'} for x in d['response']['docs']],sort_keys=True,ensure_ascii=False)"
}
dih() { curl -fsS "$solr/shop/dataimport-books" -d wt=json "$@"; }

before=$(sha256sum demo/cores/shop/conf/books.xml)
expected=$(json 'json.dumps(d,sort_keys=True,ensure_ascii=False)' < integration-tests/expected.json)

r=$(dih -d command=full-import -d synchronous=true)
check "plugin import completes" completed "$(json 'd["run"]["outcome"]' <<<"$r")"
check "plugin documents" "$expected" "$(docs shop)"

$compose run --rm java-client 2>/dev/null | grep COMPLETED
check "Java client documents" "$expected" "$(docs shop_client)"

r=$(dih -d command=full-import)
id=$(json 'd["run"]["id"]' <<<"$r")
for _ in $(seq 60); do
  r=$(dih -d command=status)
  [ "$(json 'd["status"]' <<<"$r")" = idle ] && break
  sleep 0.5
done
check "polling follows the same run" "$id completed" "$(json 'd["run"]["id"]+" "+d["run"]["outcome"]' <<<"$r")"

code() { curl -s -o /dev/null -w '%{http_code}' "$solr/shop/dataimport-books" "$@"; }
check "XML in a request is refused" 403 "$(code -d command=full-import --data-urlencode 'dataConfig=<x/>')"
check "another config file is refused" 403 "$(code -d command=full-import -d config=../x.xml)"
check "responses hide the password" 0 "$(dih | grep -c "${READER_PASSWORD:-demo-reader}" || true)"

r=$(dih -d command=full-import -d synchronous=true -d entity=missing)
check "a bad request fails" failed "$(json 'd["run"]["outcome"]' <<<"$r")"
check "and leaves the index alone" "$expected" "$(docs shop)"

check "the XML is unchanged" "$before" "$(sha256sum demo/cores/shop/conf/books.xml)"
echo "All checks passed"
