package io.solrdih.plugin;

import io.solrdih.DihException;
import io.solrdih.engine.Document;
import io.solrdih.engine.DocumentWriter;
import java.io.IOException;
import java.util.function.Consumer;
import org.apache.solr.common.SolrException;
import org.apache.solr.common.SolrInputDocument;
import org.apache.solr.common.params.SolrParams;
import org.apache.solr.core.SolrCore;
import org.apache.solr.request.SolrQueryRequest;
import org.apache.solr.request.SolrQueryRequestBase;
import org.apache.solr.response.SolrQueryResponse;
import org.apache.solr.update.AddUpdateCommand;
import org.apache.solr.update.CommitUpdateCommand;
import org.apache.solr.update.DeleteUpdateCommand;
import org.apache.solr.update.processor.UpdateRequestProcessor;

/** Writes through the core's own update processor chain. */
final class CoreWriter implements DocumentWriter {
  private final SolrQueryRequest req;
  private final UpdateRequestProcessor processor;

  /** Uses its own request, because an import outlives the HTTP request that started it. */
  CoreWriter(SolrCore core, SolrParams params) {
    req = new SolrQueryRequestBase(core, params);
    processor =
        core.getUpdateProcessorChain(params).createProcessor(req, new SolrQueryResponse());
  }

  @Override
  public void add(Document document, Consumer<String> rejected) {
    AddUpdateCommand cmd = new AddUpdateCommand(req);
    cmd.solrDoc = convert(document);
    try {
      run(() -> processor.processAdd(cmd));
    } catch (SolrException e) {
      if (e.code() != SolrException.ErrorCode.BAD_REQUEST.code) {
        throw e;
      }
      rejected.accept(e.getMessage());
    }
  }

  static SolrInputDocument convert(Document document) {
    SolrInputDocument d = new SolrInputDocument();
    document.fields().forEach(d::setField);
    document.children().forEach(c -> d.addChildDocument(convert(c)));
    return d;
  }

  @Override
  public void deleteById(String id) {
    DeleteUpdateCommand cmd = new DeleteUpdateCommand(req);
    cmd.setId(id);
    run(() -> processor.processDelete(cmd));
  }

  @Override
  public void deleteByQuery(String query) {
    DeleteUpdateCommand cmd = new DeleteUpdateCommand(req);
    cmd.setQuery(query);
    run(() -> processor.processDelete(cmd));
  }

  @Override
  public void commit(boolean optimize) {
    run(() -> processor.processCommit(new CommitUpdateCommand(req, optimize)));
  }

  @Override
  public boolean isEmpty() {
    try {
      return req.getCore().withSearcher(s -> s.getIndexReader().numDocs() == 0);
    } catch (IOException e) {
      throw new DihException("Cannot read the index", e);
    }
  }

  @Override
  public void close() {
    try {
      run(processor::finish);
    } finally {
      try {
        processor.close();
      } catch (IOException e) {
        throw new DihException("Cannot close the update chain", e);
      } finally {
        req.close();
      }
    }
  }

  private static void run(Call call) {
    try {
      call.run();
    } catch (IOException e) {
      throw new DihException("Solr rejected an update: " + e.getMessage(), e);
    }
  }

  private interface Call {
    void run() throws IOException;
  }
}
