#!/bin/bash
# Compares this project with a real Solr 8.11.4. Needs Java 21, Docker and Python 3, and the demo
# image: ./mvnw package && docker compose -f demo/compose.yaml build
# Arguments go to compare.py, such as a case name or --matrix FILE.
set -euo pipefail
cd "$(dirname "$0")"
"${MVN:-../../mvnw}" -q -f legacy-extensions/pom.xml package
mkdir -p target/solr8 target/solr10
cp legacy-extensions/target/both/*.jar legacy-extensions/target/legacy-extensions-1.jar target/solr10/
cp target/solr10/*.jar legacy-extensions/target/solr8/*.jar target/solr8/
docker run --rm --entrypoint sh solr:8.11.4 -c \
  'cat /opt/solr/dist/solr-dataimporthandler-8.11.4.jar' > target/solr8/solr-dataimporthandler-8.11.4.jar
docker compose up -d --wait
trap 'docker compose down -v >/dev/null 2>&1' EXIT
python3 -I compare.py "$@"
