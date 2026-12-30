#!/bin/bash
# Adds the Dataimport screen to the classic Solr Admin UI. Fails if Solr changed the lines it
# relies on, so an upgrade cannot silently ship without the screen.
set -euo pipefail
web=$1
here=$(cd "$(dirname "$0")" && pwd)

# insert <before|after> <file> <text that must occur once> <new line>
insert() {
  local count
  count=$(grep -cF -- "$3" "$2" || true)
  if [ "$count" != 1 ]; then
    echo "Expected one match for \"$3\" in $2, found $count" >&2
    exit 1
  fi
  WHERE=$1 ANCHOR=$3 NEW=$4 perl -i -ne '
    my $hit = index($_, $ENV{ANCHOR}) >= 0;
    print "$ENV{NEW}\n" if $hit && $ENV{WHERE} eq "before";
    print;
    print "$ENV{NEW}\n" if $hit && $ENV{WHERE} eq "after";
  ' "$2"
}

cp "$here/js/dataimport.js" "$web/js/angular/controllers/dataimport.js"
cp "$here/partials/dataimport.html" "$web/partials/dataimport.html"
cp "$here/css/dataimport.css" "$web/css/angular/dataimport.css"

insert after "$web/index.html" 'css/angular/segments.css' \
  '  <link rel="stylesheet" type="text/css" href="css/angular/dataimport.css?_=${version}">'
insert after "$web/index.html" 'js/angular/controllers/segments.js' \
  '  <script src="js/angular/controllers/dataimport.js?_=${version}"></script>'
insert before "$web/index.html" 'href="#/{{currentCore.name}}/files"' \
  '                <li ng-hide="isCloudEnabled" class="dataimport" ng-class="{active:page=='"'dataimport'"'}"><a href="#/{{currentCore.name}}/dataimport"><span>Dataimport</span></a></li>'
insert before "$web/js/angular/app.js" "when('/:core/segments', {" \
  "      when('/:core/dataimport', {
        templateUrl: 'partials/dataimport.html',
        controller: 'DataimportController'
      }).
      when('/:core/dataimport/:handler*', { // as in Solr 8: #/<core>/dataimport//<handler>
        templateUrl: 'partials/dataimport.html',
        controller: 'DataimportController'
      })."
