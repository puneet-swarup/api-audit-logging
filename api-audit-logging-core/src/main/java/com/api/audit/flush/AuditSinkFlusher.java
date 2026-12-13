package com.api.audit.flush;

import com.api.audit.spi.AuditFlushable;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;

/**
 * Flushes buffered sinks on a timer.
 *
 * <p>Without this, a partially filled batch waits for the next record or for shutdown. On a quiet service
 * that means the last records before an incident can sit in memory for hours — exactly when they matter.
 *
 * <p><b>Failure handling:</b> a failed flush is logged and the next tick tries again. It does not stop the
 * scheduler and does not propagate: the sink already reports its own failures to the pipeline, and a flusher
 * that gave up after one bad tick would quietly stop protecting the records behind it.
 *
 * <p>The executor is single-threaded and daemon, so it never holds the JVM open and never runs two flushes of
 * the same sink concurrently.
 *
 * @author Puneet Swarup
 */
@Slf4j
public class AuditSinkFlusher implements AutoCloseable {

  private final List<AuditFlushable> sinks;
  private final ScheduledExecutorService executor;

  /**
   * Creates the flusher and starts the timer.
   *
   * @param sinks the sinks to flush
   * @param intervalMillis how often to flush
   */
  public AuditSinkFlusher(List<AuditFlushable> sinks, long intervalMillis) {
    this.sinks = sinks == null ? List.of() : List.copyOf(sinks);
    long interval = intervalMillis < 1 ? 1L : intervalMillis;
    this.executor =
        Executors.newSingleThreadScheduledExecutor(
            runnable -> {
              Thread thread = new Thread(runnable, "audit-sink-flusher");
              thread.setDaemon(true);
              return thread;
            });
    executor.scheduleWithFixedDelay(this::flushQuietly, interval, interval, TimeUnit.MILLISECONDS);
    log.info("[AuditLog] flushing {} buffered sink(s) every {} ms", this.sinks.size(), interval);
  }

  /** Flushes every sink, logging failures instead of throwing. */
  void flushQuietly() {
    for (AuditFlushable sink : sinks) {
      try {
        sink.flush();
      } catch (RuntimeException ex) {
        log.warn(
            "[AuditLog] scheduled flush failed for {}: {}",
            sink.getClass().getSimpleName(),
            ex.getMessage());
      }
    }
  }

  /**
   * Reports how many records are waiting across all sinks, for a health check.
   *
   * @return the total buffered count
   */
  public int buffered() {
    int total = 0;
    for (AuditFlushable sink : sinks) {
      try {
        total += sink.buffered();
      } catch (RuntimeException ex) {
        log.debug("[AuditLog] cannot read the buffered count: {}", ex.getMessage());
      }
    }
    return total;
  }

  /** Stops the timer. */
  @Override
  public void close() {
    executor.shutdownNow();
  }
}
