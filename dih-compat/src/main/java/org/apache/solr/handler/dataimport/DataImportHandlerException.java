package org.apache.solr.handler.dataimport;

/** Same constants and constructors as in Solr 8.11. */
public class DataImportHandlerException extends RuntimeException {
  public static final int SEVERE = 500;
  public static final int WARN = 400;
  public static final int SKIP = 300;
  public static final int SKIP_ROW = 301;

  private final int errCode;

  public DataImportHandlerException(int err) {
    errCode = err;
  }

  public DataImportHandlerException(int err, String message) {
    super(message);
    errCode = err;
  }

  public DataImportHandlerException(int err, String message, Throwable cause) {
    super(message, cause);
    errCode = err;
  }

  public DataImportHandlerException(int err, Throwable cause) {
    super(cause);
    errCode = err;
  }

  public int getErrCode() {
    return errCode;
  }

  public static DataImportHandlerException wrapAndThrow(int err, Exception e) {
    throw e instanceof DataImportHandlerException d ? d : new DataImportHandlerException(err, e);
  }

  public static DataImportHandlerException wrapAndThrow(int err, Exception e, String msg) {
    throw e instanceof DataImportHandlerException d
        ? d
        : new DataImportHandlerException(err, msg, e);
  }
}
