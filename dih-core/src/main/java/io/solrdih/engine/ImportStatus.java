package io.solrdih.engine;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Live progress and the final result of one run. Safe to read from other threads. */
public final class ImportStatus {
  public enum Outcome {
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED
  }

  private final ImportRequest.Mode mode;
  private final String runId = UUID.randomUUID().toString();
  private final Instant started = Instant.now();
  final AtomicLong queries = new AtomicLong();
  final AtomicLong rows = new AtomicLong();
  final AtomicLong changed = new AtomicLong();
  final AtomicLong documents = new AtomicLong();
  final AtomicLong skipped = new AtomicLong();
  final AtomicLong failed = new AtomicLong();
  final AtomicLong deleted = new AtomicLong();
  private final Set<String> warnings = ConcurrentHashMap.newKeySet();
  private volatile Instant cleaned;
  private volatile Instant written;
  private volatile Instant committed;
  private volatile Instant finished;
  private volatile String error;
  private volatile Outcome outcome = Outcome.RUNNING;

  private volatile Instant identified;

  ImportStatus(ImportRequest.Mode mode) {
    this.mode = mode;
  }

  public ImportRequest.Mode mode() {
    return mode;
  }

  /** Root rows that a delta import found to have changed or gone. */
  public long changed() {
    return changed.get();
  }

  /** When a delta import had found its changes, or null. */
  public Instant identified() {
    return identified;
  }

  void markIdentified() {
    identified = Instant.now();
  }

  /** Keeps a short list, so a problem on every row cannot fill the memory. */
  void warn(String message) {
    if (warnings.size() < 20) {
      warnings.add(message);
    }
  }

  void markCleaned() {
    cleaned = Instant.now();
  }

  void markWritten() {
    written = Instant.now();
  }

  void markCommitted() {
    committed = Instant.now();
  }

  void finish(Outcome result, String message) {
    error = message;
    finished = Instant.now();
    outcome = result;
  }

  public String runId() {
    return runId;
  }

  public Outcome outcome() {
    return outcome;
  }

  public String error() {
    return error;
  }

  public Instant started() {
    return started;
  }

  /** When the clean step deleted documents, or null if it did not. */
  public Instant cleaned() {
    return cleaned;
  }

  /** When the last document had been sent to Solr, just before the commit. Null without a commit. */
  public Instant written() {
    return written;
  }

  public Instant committed() {
    return committed;
  }

  public Instant finished() {
    return finished;
  }

  public long queries() {
    return queries.get();
  }

  public long rows() {
    return rows.get();
  }

  public long documents() {
    return documents.get();
  }

  /** Documents dropped on request, by {@code $skipDoc} or {@code onError="skip"}. */
  public long skipped() {
    return skipped.get();
  }

  /** Documents lost because a transformer failed or Solr refused them. */
  public long failed() {
    return failed.get();
  }

  /** Deletions requested by rows. The clean step and custom code are not counted. */
  public long deleted() {
    return deleted.get();
  }

  public List<String> warnings() {
    return warnings.stream().sorted().toList();
  }

  public Duration elapsed() {
    Instant end = finished;
    return Duration.between(started, end == null ? Instant.now() : end);
  }
}
