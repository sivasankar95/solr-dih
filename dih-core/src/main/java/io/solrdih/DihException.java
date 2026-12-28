package io.solrdih;

/** A problem during an import. The kind decides how much of the import it ends. */
public class DihException extends RuntimeException {
  public enum Kind {
    /** Ends the import. */
    ABORT,
    /** Drops the document being built and carries on. */
    SKIP_DOCUMENT,
    /** Drops the current row and carries on. */
    SKIP_ROW,
    /** Drops the current top-level row, is reported as a failed document, and carries on. */
    WARN
  }

  private final Kind kind;

  public DihException(String message) {
    this(Kind.ABORT, message, null);
  }

  public DihException(String message, Throwable cause) {
    this(Kind.ABORT, message, cause);
  }

  public DihException(Kind kind, String message, Throwable cause) {
    super(message, cause);
    this.kind = kind;
  }

  public Kind kind() {
    return kind;
  }
}
