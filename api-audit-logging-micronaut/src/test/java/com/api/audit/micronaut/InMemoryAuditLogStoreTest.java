package com.api.audit.micronaut;

import static org.assertj.core.api.Assertions.assertThat;

import com.api.audit.model.AuditLogRecord;
import com.api.audit.query.AuditLogQuery;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class InMemoryAuditLogStoreTest {

  private AuditLogRecord record(String correlationId, String type) {
    return AuditLogRecord.builder()
        .serviceName("orders")
        .type(type)
        .correlationId(correlationId)
        .timestamp(LocalDateTime.now())
        .build();
  }

  @Test
  @DisplayName("GIVEN records WHEN saved THEN they are searchable by correlation id")
  void savesAndSearches() {
    InMemoryAuditLogStore store = new InMemoryAuditLogStore();
    store.save(record("corr-1", "INCOMING"));
    store.save(record("corr-2", "OUTGOING"));

    assertThat(store.search(AuditLogQuery.builder().correlationId("corr-1").build()).getContent())
        .hasSize(1);
    assertThat(store.search(AuditLogQuery.builder().type("OUTGOING").build()).getContent())
        .hasSize(1);
  }

  @Test
  @DisplayName("GIVEN more records than the capacity WHEN saved THEN the oldest are dropped")
  void isBounded() {
    InMemoryAuditLogStore store = new InMemoryAuditLogStore(2);
    store.save(record("corr-1", "INCOMING"));
    store.save(record("corr-2", "INCOMING"));
    store.save(record("corr-3", "INCOMING"));

    assertThat(store.size()).isEqualTo(2);
    assertThat(store.search(AuditLogQuery.builder().correlationId("corr-1").build()).getContent())
        .isEmpty();
  }

  @Test
  @DisplayName("GIVEN records WHEN paged THEN the page size and total are reported")
  void pages() {
    InMemoryAuditLogStore store = new InMemoryAuditLogStore();
    for (int i = 0; i < 5; i++) {
      store.save(record("corr-" + i, "INCOMING"));
    }

    var page = store.search(AuditLogQuery.builder().size(2).page(0).build());

    assertThat(page.getContent()).hasSize(2);
    assertThat(page.getTotalElements()).isEqualTo(5);
  }

  @Test
  @DisplayName("GIVEN a null query WHEN searched THEN a default page is returned")
  void toleratesANullQuery() {
    InMemoryAuditLogStore store = new InMemoryAuditLogStore();
    store.save(record("corr-1", "INCOMING"));

    assertThat(store.search(null).getContent()).hasSize(1);
  }

  @Test
  @DisplayName("GIVEN a null record WHEN saved THEN nothing is stored")
  void ignoresNullRecords() {
    InMemoryAuditLogStore store = new InMemoryAuditLogStore();

    store.save(null);

    assertThat(store.size()).isZero();
  }
}
