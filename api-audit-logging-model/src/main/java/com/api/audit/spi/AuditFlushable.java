package com.api.audit.spi;

/**
 * A store that buffers records and needs an occasional flush.
 *
 * <p>Buffered sinks (OpenSearch, S3) trade latency for throughput: one request per batch instead of one per
 * record. The cost is that a partially filled batch waits — until the next record arrives, or until the
 * application shuts down. For a low-traffic service that can mean the last records before an incident sit in
 * memory for hours, which is exactly when they matter.
 *
 * <p>Implementing this interface lets the library flush the sink on a timer, and lets a health check report
 * how much is waiting.
 *
 * @author Puneet Swarup
 */
public interface AuditFlushable {

  /**
   * Writes everything buffered.
   *
   * @throws RuntimeException when the sink rejects the batch
   */
  void flush();

  /**
   * Reports how many records are waiting to be written.
   *
   * @return the buffered count
   */
  int buffered();
}
