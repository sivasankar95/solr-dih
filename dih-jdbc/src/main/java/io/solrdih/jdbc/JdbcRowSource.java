package io.solrdih.jdbc;

import io.solrdih.DihException;
import io.solrdih.config.DihConfig.DataSourceDef;
import io.solrdih.engine.RowSource;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/** One JDBC connection, opened on first use, that streams its results. */
public final class JdbcRowSource implements RowSource {
  /** Settings that belong to DIH and must not reach the driver. */
  private static final Set<String> DIH_ONLY =
      Set.of("name", "type", "driver", "url", "batchSize", "maxRows", "readOnly",
          "autoCommit", "transactionIsolation", "holdability", "convertType", "encryptKeyFile");

  private final Map<String, String> settings;
  private final String driver;
  private final String url;
  private final ClassLoader loader;
  private final Map<String, String> columnTypes;
  private Connection connection;
  private volatile Statement running;

  /** @param columnTypes schema type by column, used when the source sets {@code convertType} */
  public JdbcRowSource(
      DataSourceDef source, Map<String, String> columnTypes, ClassLoader loader) {
    this.columnTypes = columnTypes;
    this.settings = source.attributes();
    this.loader = loader;
    this.driver = currentDriver(required("driver"));
    this.url = currentUrl(required("url"));
  }

  public static Factory factory(ClassLoader loader) {
    return (d, types) -> new JdbcRowSource(d, types, loader);
  }

  /** Connector/J renamed its driver class. */
  static String currentDriver(String name) {
    return "com.mysql.jdbc.Driver".equals(name) ? "com.mysql.cj.jdbc.Driver" : name;
  }

  /** Connector/J 8 and later reject the old spelling of this value. */
  static String currentUrl(String url) {
    return url.startsWith("jdbc:mysql:")
        ? url.replace("zeroDateTimeBehavior=convertToNull", "zeroDateTimeBehavior=CONVERT_TO_NULL")
        : url;
  }

  @Override
  public void check() {
    try {
      if (!connection().isValid(10)) {
        throw new DihException("The database connection is not usable");
      }
    } catch (SQLException e) {
      throw failed("Cannot check the database connection", e);
    }
  }

  @Override
  public Rows query(String sql) {
    Statement st = null;
    try {
      st = connection()
          .createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
      st.setFetchSize(fetchSize());
      if (settings.containsKey("maxRows")) {
        st.setMaxRows(Integer.parseInt(settings.get("maxRows")));
      }
      running = st;
      return new JdbcRows(st, st.execute(sql));
    } catch (SQLException e) {
      closeQuietly(st);
      throw failed("The query failed", e);
    }
  }

  /** MySQL reads a whole result into memory unless it is told to stream. */
  private int fetchSize() {
    String batch = settings.get("batchSize");
    if ("-1".equals(batch) || (batch == null && url.startsWith("jdbc:mysql:"))) {
      return Integer.MIN_VALUE;
    }
    return batch == null ? 500 : Integer.parseInt(batch);
  }

  @Override
  public void cancel() {
    Statement st = running;
    if (st != null) {
      try {
        st.cancel();
      } catch (SQLException e) {
        // The statement had already finished.
      }
    }
  }

  @Override
  public void close() {
    try {
      if (connection != null && !connection.getAutoCommit()) {
        connection.commit(); // as Solr 8 did, because a stored procedure may write
      }
    } catch (SQLException e) {
      // The rows were already read. Solr 8 ignored this too.
    }
    closeQuietly(connection);
    connection = null;
  }

  private Connection connection() throws SQLException {
    if (connection == null) {
      Properties p = new Properties();
      settings.forEach((k, v) -> {
        if (!DIH_ONLY.contains(k)) {
          p.setProperty(k, v);
        }
      });
      if (settings.containsKey("encryptKeyFile") && settings.containsKey("password")) {
        p.setProperty(
            "password",
            EncryptedPassword.decrypt(
                settings.get("password"), Path.of(settings.get("encryptKeyFile"))));
      }
      try {
        // Not DriverManager, which cannot see drivers in Solr's own class loader.
        Driver d = (Driver) Class.forName(driver, true, loader).getConstructor().newInstance();
        connection = d.connect(url, p);
      } catch (ReflectiveOperationException e) {
        throw new DihException("The JDBC driver " + driver + " is not installed", e);
      }
      if (connection == null) {
        throw new DihException("The driver " + driver + " does not accept this URL");
      }
      if (Boolean.parseBoolean(settings.get("readOnly"))) {
        connection.setReadOnly(true);
      }
      connection.setAutoCommit(Boolean.parseBoolean(settings.get("autoCommit")));
      String isolation = settings.get("transactionIsolation");
      if (isolation != null) {
        connection.setTransactionIsolation(isolation(isolation));
      }
    }
    return connection;
  }

  private static int isolation(String name) {
    return switch (name) {
      case "TRANSACTION_READ_UNCOMMITTED" -> Connection.TRANSACTION_READ_UNCOMMITTED;
      case "TRANSACTION_READ_COMMITTED" -> Connection.TRANSACTION_READ_COMMITTED;
      case "TRANSACTION_REPEATABLE_READ" -> Connection.TRANSACTION_REPEATABLE_READ;
      case "TRANSACTION_SERIALIZABLE" -> Connection.TRANSACTION_SERIALIZABLE;
      default -> throw new DihException("Unknown transactionIsolation " + name);
    };
  }

  private String required(String key) {
    String v = settings.get(key);
    if (v == null || v.isBlank()) {
      throw new DihException("The data source has no " + key);
    }
    return v;
  }

  private static DihException failed(String what, SQLException e) {
    return new DihException(what + ": " + e.getMessage(), e);
  }

  private static void closeQuietly(AutoCloseable c) {
    if (c != null) {
      try {
        c.close();
      } catch (Exception e) {
        // Nothing useful can be done with a failed close.
      }
    }
  }

  private final class JdbcRows implements Rows {
    private final Statement st;
    private ResultSet rs;
    private String[] labels;
    private boolean finished;
    private final boolean convert = Boolean.parseBoolean(settings.get("convertType"));

    JdbcRows(Statement st, boolean hasRows) throws SQLException {
      this.st = st;
      open(hasRows);
    }

    /** Moves to the next result that has rows. A stored procedure can return several, or none. */
    private void open(boolean hasRows) throws SQLException {
      while (!hasRows && st.getUpdateCount() != -1) {
        hasRows = st.getMoreResults();
      }
      if (!hasRows) {
        finished = true;
        rs = null;
        return;
      }
      rs = st.getResultSet();
      ResultSetMetaData m = rs.getMetaData();
      labels = new String[m.getColumnCount()];
      for (int i = 0; i < labels.length; i++) {
        labels[i] = m.getColumnLabel(i + 1);
      }
    }

    @Override
    public Map<String, Object> next() {
      try {
        while (!finished && !rs.next()) {
          open(st.getMoreResults());
        }
        if (finished) {
          return null;
        }
        Map<String, Object> row = new HashMap<>();
        for (int i = 0; i < labels.length; i++) {
          if (convert) {
            row.put(labels[i], converted(i + 1, columnTypes.get(labels[i])));
            continue;
          }
          Object v = rs.getObject(i + 1);
          if (v instanceof BigDecimal || v instanceof BigInteger) {
            v = v.toString(); // as Solr 8 did; Solr parses it back for numeric fields
          } else if (v instanceof LocalDateTime) {
            v = new DateTime(rs.getTimestamp(i + 1), v.toString());
          }
          row.put(labels[i], v);
        }
        return row;
      } catch (SQLException e) {
        throw failed("Reading rows failed", e);
      }
    }

    /** The type names are the ones Solr 8 checked for. Everything else is read as text. */
    private Object converted(int column, String type) throws SQLException {
      return switch (type == null ? "" : type) {
        case "integer", "sint" -> rs.getInt(column);
        case "long", "slong" -> rs.getLong(column);
        case "float", "sfloat" -> rs.getFloat(column);
        case "double", "sdouble" -> rs.getDouble(column);
        case "date" -> rs.getTimestamp(column);
        case "boolean" -> rs.getBoolean(column);
        case "binary" -> rs.getBytes(column);
        default -> rs.getString(column);
      };
    }

    @Override
    public void close() {
      if (!finished) {
        JdbcRowSource.this.cancel(); // or the MySQL driver would read all remaining rows first
      }
      running = null;
      closeQuietly(rs);
      closeQuietly(st);
    }
  }

  /**
   * A DATETIME value. Drivers since 8.0.23 give a LocalDateTime, so Solr 8 wrote these to text fields
   * as 2026-01-02T03:04:05 and refused documents that had them in a date field. This value has the
   * same text, and works in both.
   */
  private static final class DateTime extends Timestamp {
    private static final long serialVersionUID = 1L;
    private final String text;

    DateTime(Timestamp value, String text) {
      super(value.getTime());
      setNanos(value.getNanos());
      this.text = text;
    }

    @Override
    public String toString() {
      return text;
    }
  }
}
