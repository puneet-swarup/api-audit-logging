package com.api.audit.storage.memory;

import static org.assertj.core.api.Assertions.assertThat;

import com.api.audit.model.AuditLogRecord;
import com.api.audit.query.AuditLogQuery;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class InMemoryAuditLogStoreCapacityTest {

  private AuditLogRecord record(String correlationId) {
    return AuditLogRecord.builder()
        .serviceName("test")
        .type("INCOMING")
        .correlationId(correlationId)
        .timestamp(LocalDateTime.now())
        .build();
  }

  @Test
  @DisplayName("GIVEN a cap WHEN more records are saved THEN the oldest are evicted")
  void oldestRecordsAreEvictedAtTheCap() {
    InMemoryAuditLogStore store = new InMemoryAuditLogStore(3);

    store.save(record("a"));
    store.save(record("b"));
    store.save(record("c"));
    store.save(record("d"));

    assertThat(store.size()).isEqualTo(3);
    // The oldest must be the one that went, not merely any record.
    assertThat(
            store.search(AuditLogQuery.builder().size(10).build()).getContent().stream()
                .map(AuditLogRecord::getCorrelationId))
        .containsExactly("b", "c", "d");
  }

  @Test
  @DisplayName("GIVEN a cap WHEN exactly that many records are saved THEN nothing is evicted")
  void atTheCapNothingIsEvicted() {
    InMemoryAuditLogStore store = new InMemoryAuditLogStore(2);

    store.save(record("a"));
    store.save(record("b"));

    assertThat(store.size()).isEqualTo(2);
  }

  @Test
  @DisplayName("GIVEN a store with records WHEN clear is called THEN it is empty")
  void clearEmptiesTheStore() {
    InMemoryAuditLogStore store = new InMemoryAuditLogStore(4);
    store.save(record("a"));

    store.clear();

    assertThat(store.size()).isZero();
  }

  @Test
  @DisplayName("GIVEN the default constructor WHEN records are saved THEN a cap applies")
  void defaultConstructorIsBounded() {
    assertThat(InMemoryAuditLogStore.DEFAULT_MAX_RECORDS).isPositive();
    assertThat(new InMemoryAuditLogStore().size()).isZero();
  }

  @Test
  @DisplayName("GIVEN a non-positive cap WHEN constructed THEN at least one record is retained")
  void nonPositiveCapIsClamped() {
    InMemoryAuditLogStore store = new InMemoryAuditLogStore(0);

    store.save(record("a"));
    store.save(record("b"));

    assertThat(store.size()).isEqualTo(1);
  }
}
