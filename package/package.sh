#!/bin/bash
# Builds target/solr-dih-<version>.tgz from the JARs of the last "./mvnw package".
set -euo pipefail
cd "$(dirname "$0")/.."
version=$(sed -n 's:^  <version>\(.*\)</version>:\1:p' pom.xml)
name=solr-dih-$version
out=target/$name
rm -rf "$out" && mkdir -p "$out/lib"
for m in dih-core dih-jdbc dih-compat dih-solrj dih-solr-plugin; do
  cp "$m/target/$m-$version.jar" "$out/lib/"
done
cp demo/target/lib/*.jar "$out/lib/"
cp -r dih-ui "$out/ui"
cp demo/jenkins/dih-import.sh demo/jenkins/job-config.xml package/Dockerfile package/handler.xml RUNBOOK.md COMPATIBILITY.md "$out/"
(cd "$out" && find . -type f ! -name SHA256SUMS -print0 | sort -z | xargs -0 sha256sum > SHA256SUMS)
tar czf "target/$name.tgz" -C target "$name"
echo "target/$name.tgz"
