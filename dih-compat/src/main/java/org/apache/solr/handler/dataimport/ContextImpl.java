package org.apache.solr.handler.dataimport;

import io.solrdih.engine.ImportStatus;
import io.solrdih.engine.RowContext;
import io.solrdih.engine.RowSource;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Properties;
import org.apache.solr.core.SolrCore;

/**
 * Presents the engine's context as Solr 8's. The name matters: listeners cast to it to call {@link
 * #getLastException()}.
 */
public class ContextImpl extends Context {
  private final RowContext context;
  private final Object core;
  private final Exception lastException;

  /** @param core the {@link SolrCore}, or null outside a Solr server */
  public ContextImpl(RowContext context, Object core, Exception lastException) {
    this.context = context;
    this.core = core;
    this.lastException = lastException;
  }

  public Exception getLastException() {
    return lastException;
  }

  @Override
  public String getEntityAttribute(String name) {
    return context.entity() == null ? null : context.entity().attribute(name);
  }

  @Override
  public String getResolvedEntityAttribute(String name) {
    return context.variables().replace(getEntityAttribute(name));
  }

  @Override
  public List<Map<String, String>> getAllEntityFields() {
    return context.fields();
  }

  @Override
  public VariableResolver getVariableResolver() {
    return new VariableResolver(context.variables());
  }

  @Override
  public DataSource<Iterator<Map<String, Object>>> getDataSource() {
    return new QueryOnly(context.openSource(null));
  }

  @Override
  public DataSource<Iterator<Map<String, Object>>> getDataSource(String name) {
    return new QueryOnly(context.openSource(name));
  }

  @Override
  public EntityProcessor getEntityProcessor() {
    throw new UnsupportedOperationException("Context.getEntityProcessor is not supported");
  }

  private Map<String, Object> session(String scope) {
    return switch (scope == null ? "" : scope) {
      case SCOPE_ENTITY -> context.entitySession();
      case SCOPE_GLOBAL -> context.importSession();
      case SCOPE_DOC -> context.documentSession();
      case SCOPE_SOLR_CORE -> context.coreSession();
      default -> null;
    };
  }

  @Override
  public void setSessionAttribute(String name, Object val, String scope) {
    Map<String, Object> s = session(scope);
    if (s != null && name != null) {
      if (val == null) {
        s.remove(name);
      } else {
        s.put(name, val);
      }
    }
  }

  @Override
  public Object getSessionAttribute(String name, String scope) {
    Map<String, Object> s = session(scope);
    return s == null || name == null ? null : s.get(name);
  }

  @Override
  public Context getParentContext() {
    return context.parent() == null ? null : new ContextImpl(context.parent(), core, null);
  }

  @Override
  public Map<String, Object> getRequestParameters() {
    return context.requestParameters();
  }

  @Override
  public boolean isRootEntity() {
    return context.entity() != null && context.entity().docRoot();
  }

  @Override
  public String currentProcess() {
    return context.process().name();
  }

  @Override
  public SolrCore getSolrCore() {
    return (SolrCore) core;
  }

  @Override
  public Map<String, Object> getStats() {
    ImportStatus s = context.status();
    Map<String, Object> m = new HashMap<>();
    m.put("docCount", s.documents());
    m.put("deletedDocCount", s.deleted());
    m.put("rowCount", s.rows());
    m.put("queryCount", s.queries());
    m.put("skippedDocCount", s.skipped());
    return m;
  }

  @Override
  public String getScript() {
    return context.config().script() == null ? null : context.config().script().text();
  }

  @Override
  public String getScriptLanguage() {
    return context.config().script() == null ? null : context.config().script().language();
  }

  @Override
  public void deleteDoc(String id) {
    context.deleteById(id);
  }

  @Override
  public void deleteDocByQuery(String query) {
    context.deleteByQuery(query);
  }

  @Override
  public Object resolve(String var) {
    return getVariableResolver().resolve(var);
  }

  @Override
  public String replaceTokens(String template) {
    return context.variables().replace(template);
  }

  /** Lets custom code run its own queries on a configured data source. */
  private static final class QueryOnly extends DataSource<Iterator<Map<String, Object>>> {
    private final RowSource source;

    QueryOnly(RowSource source) {
      this.source = source;
    }

    @Override
    public void init(Context context, Properties initProps) {}

    @Override
    public Iterator<Map<String, Object>> getData(String query) {
      RowSource.Rows rows = source.query(query);
      return new Iterator<>() {
        private Map<String, Object> next = rows.next();

        @Override
        public boolean hasNext() {
          return next != null;
        }

        @Override
        public Map<String, Object> next() {
          if (next == null) {
            throw new NoSuchElementException();
          }
          Map<String, Object> row = next;
          next = rows.next();
          if (next == null) {
            rows.close();
          }
          return row;
        }
      };
    }

    @Override
    public void close() {
      source.close();
    }
  }
}
