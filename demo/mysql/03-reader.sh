#!/bin/bash
# Solr reads with its own account, which cannot change data. The other one loads the million rows.
mysql -uroot -p"$MYSQL_ROOT_PASSWORD" <<SQL
CREATE USER 'solr_reader'@'%' IDENTIFIED BY '$READER_PASSWORD';
GRANT SELECT ON $MYSQL_DATABASE.* TO 'solr_reader'@'%';
CREATE USER 'seeder'@'%' IDENTIFIED BY '$SEEDER_PASSWORD';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, DROP ON $MYSQL_DATABASE.* TO 'seeder'@'%';
SQL
