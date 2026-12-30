#!/bin/bash
# One core with user accounts, a second handler that has its own defaults, and two as Solr 8 had them.
set -e
mkdir -p /tmp/core && cp -r /opt/shop/cores/shop/conf /tmp/core/
perl -0pi -e 's{</config>\s*$}{<requestHandler name="/dataimport-keep" class="io.solrdih.plugin.DihRequestHandler">
  <lst name="defaults"><str name="config">books.xml</str><str name="clean">false</str><str name="allowGet">false</str></lst>
</requestHandler>
<requestHandler name="/dataimport-solr8" class="org.apache.solr.handler.dataimport.DataImportHandler">
  <lst name="defaults"><str name="config">books.xml</str><str name="deltaRules">books.delta.xml</str></lst>
  <lst name="invariants"><str name="clean">false</str></lst>
</requestHandler>
<requestHandler name="/dataimport-old" class="org.apache.solr.handler.dataimport.DataImportHandler">
  <lst name="defaults"><str name="config">books.xml</str><str name="deltaRules">books.delta.xml</str></lst>
</requestHandler></config>}' /tmp/core/conf/solrconfig.xml
cp /secured/security.json /var/solr/data/security.json
precreate-core shop /tmp/core
exec solr-fg --user-managed
