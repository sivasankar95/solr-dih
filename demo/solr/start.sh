#!/bin/bash
# shop holds every type of document and is filled by the plugin, shop_client by the Java client, and shop_verify by the
# plugin again, to compare a fresh full import with shop.
set -e
mkdir -p /tmp/core && cp -r /opt/shop/conf /tmp/core/
precreate-core shop /tmp/core
precreate-core shop_client /tmp/core
precreate-core shop_verify /tmp/core
exec solr-fg --user-managed
