# Adds the import handler and the Dataimport screen to Solr. Other JDBC drivers and your own
# transformer JARs also go into /opt/solr/lib.
FROM solr:10.1.0
USER root
COPY lib/*.jar /opt/solr/lib/
COPY ui /tmp/ui
RUN bash /tmp/ui/install.sh /opt/solr/server/solr-webapp/webapp && rm -r /tmp/ui
USER solr
