# Build context is the repository root, after "./mvnw package".
FROM solr:10.1.0
USER root
COPY dih-core/target/dih-core-*.jar dih-jdbc/target/dih-jdbc-*.jar \
     dih-compat/target/dih-compat-*.jar dih-solrj/target/dih-solrj-*.jar dih-solr-plugin/target/dih-solr-plugin-*.jar \
     demo/target/lib/*.jar /opt/solr/lib/
COPY dih-ui /tmp/dih-ui
RUN bash /tmp/dih-ui/install.sh /opt/solr/server/solr-webapp/webapp && rm -r /tmp/dih-ui
COPY demo/solr/conf /opt/shop/conf
COPY demo/solr/sales /opt/shop/sales
COPY demo/solr/start.sh /opt/shop/start.sh
USER solr
CMD ["bash", "/opt/shop/start.sh"]
