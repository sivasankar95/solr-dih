#!/bin/bash
# start.sh <lucene version> <handler class> <start command...>
# Creates one core with a handler per case, so both servers read the very same XML files.
# "legacy" makes this project save checkpoints when Solr 8 did; Solr 8 ignores the setting.
set -e
version=$1 class=$2; shift 2
core=/var/solr/data/parity
mkdir -p "$core/conf" "$core/lib"
cp /parity/conf/schema.xml "$core/conf/"
cp /parity/lib/*.jar "$core/lib/"
{
  echo "<config><luceneMatchVersion>$version</luceneMatchVersion>"
  echo '<schemaFactory class="ClassicIndexSchemaFactory"/>'
  echo '<updateHandler class="solr.DirectUpdateHandler2"/><requestHandler name="/select" class="solr.SearchHandler"/>'
  for f in /parity/cases/*.xml; do
    cp "$f" "$core/conf/"
    name=$(basename "$f" .xml)
    echo "<requestHandler name=\"/$name\" class=\"$class\"><lst name=\"defaults\"><str name=\"config\">$name.xml</str><str name=\"checkpoint\">legacy</str></lst></requestHandler>"
  done
  echo '</config>'
} > "$core/conf/solrconfig.xml"
touch "$core/core.properties"
exec "$@"
