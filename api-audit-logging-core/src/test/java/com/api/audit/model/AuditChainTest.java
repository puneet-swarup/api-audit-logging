package com.api.audit.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AuditChainTest {

  private AuditLogRecord record(String correlationId, String url) {
    return AuditLogRecord.builder()
        .serviceName("orders")
        .type("INCOMING")
        .actor("alice")
        .action("GET")
        .resource(url)
        .outcome(AuditOutcome.SUCCESS)
        .url(url)
        .correlationId(correlationId)
        .httpStatus(200)
        .duration(12L)
        .tags(Map.of("env", "test"))
        .timestamp(LocalDateTime.of(2026, 12, 6, 10, 0))
        .build();
  }

  private List<AuditLogRecord> chain(int count) {
    List<AuditLogRecord> records = new ArrayList<>();
    String previous = AuditChain.GENESIS;
    for (int i = 0; i < count; i++) {
      AuditLogRecord chained = AuditChain.chain(record("corr-" + i, "/orders/" + i), previous);
      records.add(chained);
      previous = chained.getRecordHash();
    }
    return records;
  }

  @Test
  @DisplayName("GIVEN the same record WHEN hashed twice THEN the digest is stable")
  void hashIsStable() {
    AuditLogRecord record = record("corr-1", "/orders/1");

    assertThat(AuditChain.hash(record, AuditChain.GENESIS))
        .isEqualTo(AuditChain.hash(record, AuditChain.GENESIS))
        .hasSize(64);
  }

  @Test
  @DisplayName("GIVEN a different predecessor WHEN hashed THEN the digest changes")
  void hashDependsOnThePredecessor() {
    AuditLogRecord record = record("corr-1", "/orders/1");

    assertThat(AuditChain.hash(record, AuditChain.GENESIS))
        .isNotEqualTo(AuditChain.hash(record, "a".repeat(64)));
  }

  @Test
  @DisplayName("GIVEN a chain WHEN verified THEN it is intact")
  void intactChainVerifies() {
    assertThat(AuditChain.verify(chain(5))).isEmpty();
  }

  @Test
  @DisplayName("GIVEN an altered record WHEN verified THEN the alteration is located")
  void detectsAlteration() {
    List<AuditLogRecord> records = chain(5);
    records.set(2, records.get(2).toBuilder().actor("mallory").build());

    assertThat(AuditChain.verify(records)).hasValueSatisfying(
        message -> assertThat(message).contains("record 2").contains("altered"));
  }

  @Test
  @DisplayName("GIVEN a removed record WHEN verified THEN the break is located")
  void detectsRemoval() {
    List<AuditLogRecord> records = chain(5);
    records.remove(2);

    assertThat(AuditChain.verify(records)).hasValueSatisfying(
        message -> assertThat(message).contains("record 2").contains("does not link"));
  }

  @Test
  @DisplayName("GIVEN a reordered pair WHEN verified THEN the break is located")
  void detectsReordering() {
    List<AuditLogRecord> records = chain(4);
    java.util.Collections.swap(records, 1, 2);

    assertThat(AuditChain.verify(records)).isPresent();
  }

  @Test
  @DisplayName("GIVEN a record with tags in a different order WHEN verified THEN it still passes")
  void tagOrderDoesNotBreakTheChain() {
    AuditLogRecord first =
        AuditChain.chain(record("c", "/o").toBuilder().tags(Map.of("a", "1", "b", "2")).build(), AuditChain.GENESIS);
    AuditLogRecord second =
        AuditChain.chain(record("c", "/o").toBuilder().tags(Map.of("b", "2", "a", "1")).build(), first.getRecordHash());

    // Tags are canonicalised by key, so the same tags in a different order must give the same digest.
    assertThat(first.getRecordHash())
        .isEqualTo(
            AuditChain.hash(
                record("c", "/o").toBuilder().tags(Map.of("b", "2", "a", "1")).build(),
                AuditChain.GENESIS));
    assertThat(AuditChain.verify(List.of(first, second))).isEmpty();
  }

  @Test
  @DisplayName("GIVEN the first record WHEN chained THEN it links to genesis")
  void firstRecordLinksToGenesis() {
    AuditLogRecord chained = AuditChain.chain(record("c", "/o"), null);

    assertThat(chained.getPreviousHash()).isEqualTo(AuditChain.GENESIS);
  }

  @Test
  @DisplayName("GIVEN an empty list WHEN verified THEN nothing is reported")
  void emptyListVerifies() {
    assertThat(AuditChain.verify(List.of())).isEmpty();
    assertThat(AuditChain.verify(null)).isEmpty();
  }
}
