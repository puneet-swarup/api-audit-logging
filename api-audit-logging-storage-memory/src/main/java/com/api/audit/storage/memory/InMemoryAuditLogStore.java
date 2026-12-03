package com.api.audit.storage.memory;

import com.api.audit.model.AuditLogRecord;
import com.api.audit.query.AuditLogPage;
import com.api.audit.query.AuditLogQuery;
import com.api.audit.spi.AuditLogSearchStore;
import com.api.audit.spi.AuditLogStore;
import com.api.audit.spi.AuditRetentionPolicy;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import lombok.extern.slf4j.Slf4j;

/**
 * In-memory implementation of audit storage.
 *
 * <p>This store is useful for local development, sample applications, and focused integration tests
 * where bringing up a database would add noise. It is intentionally simple: records live only for
 * the lifetime of the application process and are not meant for production retention.
 *
 * <p>The implementation is thread-safe for concurrent writes from the async audit executor.
 *
 * @author Puneet Swarup
 */
@Slf4j
public class InMemoryAuditLogStore
    implements AuditLogStore, AuditLogSearchStore, AuditRetentionPolicy {

  /** Default cap: enough for demos, tests and short-lived windows, small enough to be safe. */
  public static final int DEFAULT_MAX_RECORDS = 10_000;

  private final int maxRecords;
  private final Deque<AuditLogRecord> records = new ArrayDeque<>();
  private final Object lock = new Object();

  /** Creates a store that keeps at most {@value #DEFAULT_MAX_RECORDS} records. */
  public InMemoryAuditLogStore() {
    this(DEFAULT_MAX_RECORDS);
  }

  /**
   * Creates a store with an explicit cap.
   *
   * <p>Oldest records are evicted once the cap is reached. The store is for demos, tests and short
   * windows, so an unbounded buffer would simply be an out-of-memory bug waiting for a long-running
   * process.
   *
   * @param maxRecords the maximum number of records to retain; must be positive
   */
  public InMemoryAuditLogStore(int maxRecords) {
    this.maxRecords = Math.max(1, maxRecords);
  }

  /**
   * Returns how many records are currently retained.
   *
   * @return the retained record count
   */
  public int size() {
    synchronized (lock) {
      return records.size();
    }
  }

  /** Stores a record in process memory, evicting the oldest when the cap is reached. */
  @Override
  public void save(AuditLogRecord record) {
    synchronized (lock) {
      records.addLast(record);
      while (records.size() > maxRecords) {
        records.removeFirst();
      }
    }
  }

  /**
   * Removes records captured before the cutoff.
   *
   * @param cutoff the exclusive upper bound on record timestamp
   * @return the number of removed records
   */
  @Override
  public long purgeBefore(java.time.LocalDateTime cutoff) {
    synchronized (lock) {
      int before = records.size();
      records.removeIf(
          record -> record.getTimestamp() != null && record.getTimestamp().isBefore(cutoff));
      return before - records.size();
    }
  }

  /** Searches in-memory records using the framework-neutral query contract. */
  @Override
  public AuditLogPage<AuditLogRecord> search(AuditLogQuery query) {
    List<AuditLogRecord> snapshot;
    synchronized (lock) {
      snapshot = new ArrayList<>(records);
    }

    List<AuditLogRecord> filtered =
        snapshot.stream()
            .filter(
                r ->
                    query.getCorrelationId() == null
                        || query.getCorrelationId().equals(r.getCorrelationId()))
            .filter(r -> query.getStart() == null || !r.getTimestamp().isBefore(query.getStart()))
            .filter(r -> query.getEnd() == null || !r.getTimestamp().isAfter(query.getEnd()))
            .filter(r -> query.getType() == null || query.getType().equals(r.getType()))
            .filter(
                r ->
                    query.getUrl() == null
                        || (r.getUrl() != null && r.getUrl().contains(query.getUrl())))
            .filter(
                r ->
                    query.getServiceName() == null
                        || query.getServiceName().equals(r.getServiceName()))
            .filter(r -> query.getMethod() == null || query.getMethod().equals(r.getMethod()))
            .filter(
                r ->
                    query.getHttpStatus() == null
                        || query.getHttpStatus().equals(r.getHttpStatus()))
            .filter(r -> query.getClientIp() == null || query.getClientIp().equals(r.getClientIp()))
            .filter(
                r ->
                    query.getPrincipalName() == null
                        || query.getPrincipalName().equals(r.getPrincipalName()))
            .filter(
                r -> query.getErrorType() == null || query.getErrorType().equals(r.getErrorType()))
            .filter(r -> matchesTags(r, query.getTagKey(), query.getTagValue()))
            .sorted(timestampComparator(query.isSortAscending()))
            .toList();

    int size = query.effectiveSize();
    int startIndex = (int) query.offset();
    if (startIndex >= filtered.size()) {
      return new AuditLogPage<>(List.of(), query.effectivePage(), size, filtered.size());
    }
    int endIndex = Math.min(startIndex + size, filtered.size());
    return new AuditLogPage<>(
        filtered.subList(startIndex, endIndex), query.effectivePage(), size, filtered.size());
  }

  private Comparator<AuditLogRecord> timestampComparator(boolean ascending) {
    Comparator<AuditLogRecord> comparator = Comparator.comparing(AuditLogRecord::getTimestamp);
    return ascending ? comparator : comparator.reversed();
  }

  /**
   * Returns whether a record satisfies the tag filter. When no key is supplied every record
   * matches. When a key is supplied, the record must carry that key; when a value is also supplied,
   * the value must match exactly.
   *
   * @param record the candidate record
   * @param tagKey the required tag key; may be {@code null}
   * @param tagValue the required tag value; may be {@code null}
   * @return {@code true} when the record matches the tag filter
   */
  private boolean matchesTags(AuditLogRecord record, String tagKey, String tagValue) {
    if (tagKey == null || tagKey.isBlank()) {
      return true;
    }
    Map<String, String> tags = record.getTags();
    if (tags == null || !tags.containsKey(tagKey)) {
      return false;
    }
    return tagValue == null || tagValue.equals(tags.get(tagKey));
  }

  /** Clears all records. Intended for tests and demo reset flows. */
  public void clear() {
    synchronized (lock) {
      records.clear();
    }
  }
}
