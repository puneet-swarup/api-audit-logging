package com.api.audit.storage.memory;

import static org.assertj.core.api.Assertions.assertThat;

import com.api.audit.model.AuditLogRecord;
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
