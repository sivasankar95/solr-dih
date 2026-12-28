package io.solrdih.solrj;

import io.solrdih.DihException;
import io.solrdih.engine.Document;
import io.solrdih.engine.DocumentWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.apache.solr.client.solrj.SolrClient;
import org.apache.solr.client.solrj.SolrServerException;
import org.apache.solr.client.solrj.request.SolrQuery;
import org.apache.solr.common.SolrException;
import org.apache.solr.common.SolrInputDocument;

/** Sends documents to a core in batches. Does not close the client it was given. */
public final class SolrJWriter implements DocumentWriter {
  private static final int BATCH = 500;

  private final SolrClient client;
  private final String core;
  private final List<SolrInputDocument> pending = new ArrayList<>();
  private Consumer<String> rejected;

  public SolrJWriter(SolrClient client, String core) {
    this.client = client;
    this.core = core;
  }

  @Override
  public void add(Document document, Consumer<String> rejected) {
    this.rejected = rejected;
    pending.add(convert(document));
    if (pending.size() >= BATCH) {
      flush();
    }
  }

  private static SolrInputDocument convert(Document document) {
    SolrInputDocument d = new SolrInputDocument();
    document.fields().forEach(d::setField);
    document.children().forEach(c -> d.addChildDocument(convert(c)));
    return d;
  }

  @Override
  public void deleteById(String id) {
    flush();
    send(() -> client.deleteById(core, id));
  }

  @Override
  public void deleteByQuery(String query) {
    flush();
    send(() -> client.deleteByQuery(core, query));
  }

  @Override
  public void commit(boolean optimize) {
    flush();
    send(() -> optimize ? client.optimize(core) : client.commit(core));
  }

  @Override
  public boolean isEmpty() {
    try {
      return client.query(core, new SolrQuery("*:*").setRows(0)).getResults().getNumFound() == 0;
    } catch (SolrServerException | IOException e) {
      throw new DihException("Cannot query " + core + ": " + e.getMessage(), e);
    }
  }

  @Override
  public void close() {
    pending.clear();
  }

  private void flush() {
    if (pending.isEmpty()) {
      return;
    }
    try {
      send(() -> client.add(core, pending));
    } catch (SolrException batch) {
      // Solr stops at the first document it refuses, so send them singly to find which ones.
      requireBadRequest(batch);
      for (SolrInputDocument d : pending) {
        try {
          send(() -> client.add(core, d));
        } catch (SolrException e) {
          requireBadRequest(e);
          rejected.accept(e.getMessage());
        }
      }
    }
    pending.clear();
  }

  private static void requireBadRequest(SolrException e) {
    if (e.code() != SolrException.ErrorCode.BAD_REQUEST.code) {
      throw e;
    }
  }

  private static void send(Call call) {
    try {
      call.run();
    } catch (SolrServerException | IOException e) {
      throw new DihException("Solr rejected an update: " + e.getMessage(), e);
    }
  }

  private interface Call {
    Object run() throws SolrServerException, IOException;
  }
}
