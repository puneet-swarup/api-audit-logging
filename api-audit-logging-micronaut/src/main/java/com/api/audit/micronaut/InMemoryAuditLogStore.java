package com.api.audit.micronaut;

import com.api.audit.model.AuditLogRecord;
import com.api.audit.query.AuditLogPage;
import com.api.audit.query.AuditLogQuery;
import com.api.audit.spi.AuditLogSearchStore;
import com.api.audit.spi.AuditLogStore;
import jakarta.inject.Singleton;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * A bounded in-memory store, the adapter's default.
 *
 * <p>It exists so the adapter is useful with no configuration at all — records are queryable through {@link
 * #search} for a recent window, which is enough to verify an integration and to expose a debug endpoint. It is
 * not a production store: the bound is deliberate, so a forgotten configuration cannot become an unbounded
 * memory leak.
 *
 * <p><b>Replacing it:</b> declare your own {@link AuditLogStore} bean annotated
 * {@code @Replaces(InMemoryAuditLogStore.class)}. It is not conditional on its own type — a
 * {@code @Requires(missingBeans = AuditLogStore.class)} here would be self-referential and Micronaut would
 * skip the bean entirely.
 *
 * @author Puneet Swarup
 */
@Singleton
public class InMemoryAuditLogStore implements AuditLogStore, AuditLogSearchStore {

  private static final int DEFAULT_CAPACITY = 10_000;

  private final Deque<AuditLogRecord> records = new ArrayDeque<>();
  private final int capacity;

  /** Creates the store with the default capacity. */
  public InMemoryAuditLogStore() {
    this(DEFAULT_CAPACITY);
  }

  /**
   * Creates the store with an explicit capacity.
   *
   * @param capacity the maximum number of records held
   */
  public InMemoryAuditLogStore(int capacity) {
    this.capacity = capacity < 1 ? 1 : capacity;
  }

  @Override
  public synchronized void save(AuditLogRecord record) {
    if (record == null) {
      return;
    }
    records.addLast(record);
    while (records.size() > capacity) {
      records.removeFirst();
    }
  }

  @Override
  public synchronized AuditLogPage<AuditLogRecord> search(AuditLogQuery query) {
    AuditLogQuery effective = query == null ? AuditLogQuery.builder().build() : query;
    List<AuditLogRecord> matching = new ArrayList<>();
    for (AuditLogRecord record : records) {
      if (matches(record, effective)) {
        matching.add(record);
      }
    }
    int size = effective.getSize() <= 0 ? 20 : effective.getSize();
    int from = Math.min(effective.getPage() * size, matching.size());
    int to = Math.min(from + size, matching.size());
    return new AuditLogPage<>(matching.subList(from, to), effective.getPage(), size, matching.size());
  }

  private boolean matches(AuditLogRecord record, AuditLogQuery query) {
    return equalsIfPresent(query.getCorrelationId(), record.getCorrelationId())
        && equalsIfPresent(query.getType(), record.getType())
        && equalsIfPresent(query.getServiceName(), record.getServiceName())
        && equalsIfPresent(query.getPrincipalName(), record.getPrincipalName());
  }

  private boolean equalsIfPresent(String expected, String actual) {
    return expected == null || expected.isBlank() || expected.equals(actual);
  }

  /**
   * Reports how many records are held.
   *
   * @return the count
   */
  public synchronized int size() {
    return records.size();
  }

  /** Removes every record, for tests. */
  public synchronized void clear() {
    records.clear();
  }
}
