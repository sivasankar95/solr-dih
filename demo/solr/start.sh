#!/bin/bash
# shop is filled by the plugin, shop_client by the Java client, and shop_verify by the
# plugin again, to compare a fresh full import with shop. sales has its own schema, for the CSV file.
set -e
mkdir -p /tmp/core && cp -r /opt/shop/conf /tmp/core/
precreate-core shop /tmp/core
precreate-core shop_client /tmp/core
precreate-core shop_verify /tmp/core
mkdir -p /tmp/sales && cp -r /opt/shop/sales /tmp/sales/conf
precreate-core sales /tmp/sales
exec solr-fg --user-managed
