#!/bin/bash
# Installs the package on a clean Solr image and checks that it works without the demo.
set -euo pipefail
cd "$(dirname "$0")/.."
tgz=$(bash package/package.sh)
work=$(mktemp -d)
name=solr-dih-package-test
trap 'docker rm -f $name >/dev/null 2>&1; docker rmi -f $name >/dev/null 2>&1; rm -rf "$work"' EXIT
tar xzf "$tgz" -C "$work" --strip-components 1
(cd "$work" && sha256sum --quiet -c SHA256SUMS)
docker build -q -t "$name" "$work" >/dev/null

mkdir "$work/conf"
cat > "$work/conf/data-config.xml" <<XML
<dataConfig>
  <dataSource driver="com.mysql.cj.jdbc.Driver" url="jdbc:mysql://127.0.0.1:1/none" user="u" password="hide-me"/>
  <document><entity name="page" query="SELECT 1 AS id"/></document>
</dataConfig>
XML
cp "$work/handler.xml" "$work/conf/"
chmod -R a+rX "$work"
port=${PACKAGE_PORT:-8986}
docker run -d --name $name -p "127.0.0.1:$port:8983" -v "$work/conf:/extra:ro" "$name" bash -c '
  cp -r /opt/solr/server/solr/configsets/_default /tmp/core
  cp /extra/data-config.xml /tmp/core/conf/
  sed -i -e "/<\/config>/{r /extra/handler.xml
    d}" /tmp/core/conf/solrconfig.xml
  echo "</config>" >> /tmp/core/conf/solrconfig.xml
  precreate-core test /tmp/core && exec solr-fg --user-managed' >/dev/null
solr=http://localhost:$port/solr
for _ in $(seq 60); do curl -fsS "$solr/test/dataimport" >/dev/null 2>&1 && break; sleep 1; done

check() { if grep -q -- "$2" <<<"$3"; then echo "ok    $1"; else echo "FAIL  $1: $3"; exit 1; fi; }
check "the handler answers" '"entities":\["page"\]' "$(curl -fsS "$solr/test/dataimport")"
check "the screen is installed" "Clean" "$(curl -fsS "$solr/partials/dataimport.html")"
check "the password is hidden" 'password="\*\*\*"' "$(curl -fsS "$solr/test/dataimport?command=show-config")"
curl -fsS "$solr/test/update?commit=true" -H 'Content-Type: application/json' -d '[{"id":"old"}]' >/dev/null
check "without a database the import fails" '"outcome":"failed"' \
  "$(curl -fsS "$solr/test/dataimport?command=full-import&synchronous=true")"
check "and keeps the old documents" '"numFound":1' "$(curl -fsS "$solr/test/select?q=id:old")"
echo "The package works: $tgz"
