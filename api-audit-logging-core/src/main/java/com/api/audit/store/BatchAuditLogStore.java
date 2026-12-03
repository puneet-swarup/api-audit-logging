package com.api.audit.store;

import com.api.audit.model.AuditLogRecord;
import com.api.audit.spi.AuditLogStore;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;

/**
 * Store decorator that writes records to the delegate in batches.
 *
 * <p><b>Why:</b> the async listener hands over one record at a time, so a JDBC or JPA store issues one
 * round trip per record. At a few hundred audits per second that is a few hundred round trips. Buffering
 * a small number of records and handing them over in one call lets a store that supports batching issue
 * a single statement for the whole group.
 *
 * <p><b>Durability trade-off:</b> records are held for at most {@code flushIntervalMs} (or until
 * {@code maxBatchSize} accumulates), so a crash can lose the records still in the buffer. That is
 * acceptable for an asynchronous audit trail whose records are already published asynchronously, but it
 * is a deliberate choice: a {@code maxBatchSize} of 1 flushes on every save, so a record is never held
 * in the buffer.
 *
 * <p><b>Failure handling:</b> a delegate failure never propagates to the caller. The batch is logged
 * and dropped, because a broken audit sink must not break the application.
 *
 * <p>The class is thread-safe. {@link #flush()} and {@link #close()} drain the buffer synchronously, so
 * shutdown does not lose what is buffered.
 *
 * @author Puneet Swarup
 */
@Slf4j
public class BatchAuditLogStore implements AuditLogStore, AutoCloseable {

  /** How long {@link #close()} waits for an in-flight batch write before giving up on it. */
  private static final long SHUTDOWN_GRACE_MS = 10_000;

  private final AuditLogStore delegate;
  private final int maxBatchSize;
  private final long flushIntervalMs;
  private final ScheduledExecutorService scheduler;
  private final Object lock = new Object();
  private final List<AuditLogRecord> buffer = new ArrayList<>();
  private volatile boolean closed;

  /**
   * Creates the decorator.
   *
   * @param delegate the store that actually persists the records
   * @param maxBatchSize records to accumulate before flushing; values below 2 disable batching
   * @param flushIntervalMs the maximum time a buffered record waits before being written
   */
  public BatchAuditLogStore(AuditLogStore delegate, int maxBatchSize, long flushIntervalMs) {
    this.delegate = delegate;
    this.maxBatchSize = Math.max(1, maxBatchSize);
    this.flushIntervalMs = Math.max(1, flushIntervalMs);
    this.scheduler =
        Executors.newSingleThreadScheduledExecutor(
            runnable -> {
              Thread thread = new Thread(runnable, "audit-log-batch-flush");
              thread.setDaemon(true);
              return thread;
            });
    this.scheduler.scheduleWithFixedDelay(
        this::flushQuietly, this.flushIntervalMs, this.flushIntervalMs, TimeUnit.MILLISECONDS);
  }

  @Override
  public void save(AuditLogRecord record) {
    boolean flushNow;
    boolean writeThrough;
    synchronized (lock) {
      writeThrough = closed;
      if (!writeThrough) {
        buffer.add(record);
      }
      flushNow = !writeThrough && buffer.size() >= maxBatchSize;
    }
    if (writeThrough) {
      // Shutting down: write straight through rather than silently dropping the record. The delegate
      // call happens outside the lock so a slow sink cannot serialise every other caller.
      write(List.of(record));
      return;
    }
    if (flushNow) {
      flush();
    }
  }

  @Override
  public void saveAll(List<AuditLogRecord> records) {
    if (records == null || records.isEmpty()) {
      return;
    }
    boolean writeThrough;
    synchronized (lock) {
      writeThrough = closed;
      if (!writeThrough) {
        buffer.addAll(records);
      }
    }
    if (writeThrough) {
      write(records);
      return;
    }
    flush();
  }

  /**
   * Writes everything currently buffered.
   *
   * <p>Safe to call from any thread and at any time; the buffer is drained under the same lock used by
   * {@link #save(AuditLogRecord)}, so no record is written twice and none is skipped.
   */
  public void flush() {
    List<AuditLogRecord> batch;
    synchronized (lock) {
      if (buffer.isEmpty()) {
        return;
      }
      batch = new ArrayList<>(buffer);
      buffer.clear();
    }
    write(batch);
  }

  /**
   * Returns how many records are currently buffered. Intended for tests and diagnostics.
   *
   * @return the buffered record count
   */
  public int bufferedCount() {
    synchronized (lock) {
      return buffer.size();
    }
  }

  /** Flushes the remaining records and stops the background flusher. */
  @Override
  public void close() {
    closed = true;
    scheduler.shutdown();
    try {
      // Let an in-flight flush finish; interrupting it could abort the write and drop the batch.
      if (!scheduler.awaitTermination(SHUTDOWN_GRACE_MS, TimeUnit.MILLISECONDS)) {
        scheduler.shutdownNow();
      }
    } catch (InterruptedException ex) {
      scheduler.shutdownNow();
      Thread.currentThread().interrupt();
    }
    flush();
  }

  private void flushQuietly() {
    try {
      flush();
    } catch (Throwable ex) {
      // A Throwable escaping a scheduleWithFixedDelay task cancels every future run, after which
      // records would only be written when the batch fills. Swallow and keep the flusher alive.
      log.warn("[AuditLog] background batch flush failed", ex);
    }
  }

  private void write(List<AuditLogRecord> batch) {
    try {
      delegate.saveAll(batch);
    } catch (Throwable ex) {
      // The SPI forbids throwing into the caller, which includes the write-through path used after
      // close(). JVM-fatal errors are the exception: swallowing those would hide unrecoverable state.
      // ThreadDeath is deliberately not listed; it is deprecated for removal and would add a compiler
      // warning to every build of this module.
      if (ex instanceof VirtualMachineError) {
        throw (Error) ex;
      }
      log.error("[AuditLog] failed to write a batch of {} audit record(s)", batch.size(), ex);
    }
  }
}
