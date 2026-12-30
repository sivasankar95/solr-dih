#!/bin/bash
# Gives each core its own folder with its own solrconfig.xml, schema and import files, all taken from
# demo/cores. They are links, so an edited import file only needs Reload in the Dataimport screen.
set -e
core() { # core <name> <folder in demo/cores>...; a later folder replaces files of an earlier one
  local dir=/var/solr/data/$1
  mkdir -p "$dir/conf"
  [ -f "$dir/core.properties" ] || echo "name=$1" > "$dir/core.properties"
  shift
  for folder in "$@"; do ln -sf /opt/shop/cores/"$folder"/conf/* "$dir/conf/"; done
}
core shop shop
core directory directory
# Two copies of shop that the checks compare it with. The Java client fills the first, the plugin the second.
core shop_client shop shop_client
core shop_verify shop shop_verify
exec solr-fg --user-managed
