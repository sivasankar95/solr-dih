#!/bin/bash
# Runs a DIH import from a Jenkins "Execute shell" step.
#
#   dih-import.sh <trigger|poll|wait> <handler url> <full-import|delta-import> [name=value ...]
#   dih-import.sh poll http://localhost:8983/solr/shop/dataimport-books delta-import
#
# trigger  starts the import and returns
# poll     starts it and asks every POLL_SECONDS (default 5) how that same run is doing
# wait     keeps one request open until the import has ended
#
# Exit codes: 0 completed (or started, for trigger), 1 failed or cancelled, 2 Solr was already
# busy, 3 no usable answer. After 3 the import may still be running, so check before starting again.
# With MAX_SECONDS, wait and poll stop waiting after that time; the import itself goes on.
# If Solr needs a login, put it in a netrc file and set NETRC to its path.
set -uo pipefail
mode=$1 url=$2 command=$3; shift 3
deadline=$((SECONDS + ${MAX_SECONDS:-86400}))
curl=(curl -fsS ${NETRC:+--netrc-file "$NETRC"} -d wt=json)
options=() # Bash 3.2, as on a Mac, needs the longer form below when this is empty
for o in "$@"; do options+=(--data-urlencode "$o"); done

# field <name>: reads the first text field with that name from the answer in $r. It needs only
# standard tools, because Jenkins images often have neither Python nor jq.
field() {
  tr -d '\n' <<<"$r" | grep -oE "\"$1\": *\"([^\"\\\\]|\\\\.)*\"" | head -n 1 |
    sed -E 's/^"[^"]*": *"//; s/"$//'
}
finish() {
  tr -d '\n' <<<"$r" | grep -oE '"statusMessages": *\{[^}]*\}' | sed -E 's/ +/ /g'
  case $1 in
    completed) exit 0 ;;
    failed | cancelled | interrupted) echo "Import $id $1: $(field error)" >&2; exit 1 ;;
    *) echo "No usable answer from $url" >&2; exit 3 ;;
  esac
}

sync=false limit=60
if [ "$mode" = wait ]; then sync=true limit=${MAX_SECONDS:-86400}; fi
if ! r=$("${curl[@]}" --max-time "$limit" "$url" -d "command=$command" -d "synchronous=$sync" ${options[@]+"${options[@]}"}); then
  echo "The request failed. See $url?command=status before starting again." >&2
  exit 3
fi
id=$(field id)
if [ -n "$(field importResponse)" ]; then
  echo "Not started: $(field importResponse) Active run: $id" >&2
  exit 2
fi
echo "Import $id started"
case $mode in
  trigger) exit 0 ;;
  wait) finish "$(field outcome)" ;;
  poll)
    misses=0
    while [ "$SECONDS" -lt "$deadline" ]; do
      sleep "${POLL_SECONDS:-5}"
      if r=$("${curl[@]}" --max-time 60 "$url" -d command=status -d "run=$id"); then
        misses=0
        outcome=$(field outcome)
        [ "$outcome" = running ] || finish "$outcome"
      elif [ $((misses += 1)) -ge 10 ]; then
        break
      fi
    done
    echo "Stopped waiting for import $id. It may still be running." >&2
    exit 3
    ;;
esac
