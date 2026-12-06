package com.api.audit.store;

import static org.assertj.core.api.Assertions.assertThat;

import com.api.audit.model.AuditChain;
import com.api.audit.model.AuditLogRecord;
import com.api.audit.spi.AuditLogStore;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ChainedAuditLogStoreTest {

  private final List<AuditLogRecord> written = new ArrayList<>();
  private final AuditLogStore delegate = new AuditLogStore() {
    @Override
    public void save(AuditLogRecord record) {
      written.add(record);
    }

    @Override
    public synchronized void saveAll(List<AuditLogRecord> records) {
      written.addAll(records);
    }
  };

  private AuditLogRecord record(String correlationId) {
    return AuditLogRecord.builder()
        .serviceName("orders")
        .type("INCOMING")
        .correlationId(correlationId)
        .timestamp(LocalDateTime.of(2026, 12, 6, 10, 0))
        .build();
  }

  @Test
  @DisplayName("GIVEN records saved through the decorator WHEN read back THEN the chain verifies")
  void chainsWhatItWrites() {
    ChainedAuditLogStore store = new ChainedAuditLogStore(delegate);

    store.save(record("a"));
    store.save(record("b"));
    store.save(record("c"));

    assertThat(written).hasSize(3);
    assertThat(AuditChain.verify(written)).isEmpty();
    assertThat(store.tail()).isEqualTo(written.get(2).getRecordHash());
  }

  @Test
  @DisplayName("GIVEN a batch WHEN saveAll is used THEN the chain still verifies")
  void chainsBatches() {
    ChainedAuditLogStore store = new ChainedAuditLogStore(delegate);

    store.saveAll(List.of(record("a"), record("b"), record("c")));

    assertThat(AuditChain.verify(written)).isEmpty();
  }

  @Test
  @DisplayName("GIVEN the first record WHEN written THEN it links to genesis")
  void firstRecordLinksToGenesis() {
    new ChainedAuditLogStore(delegate).save(record("a"));

    assertThat(written.get(0).getPreviousHash()).isEqualTo(AuditChain.GENESIS);
  }

  @Test
  @DisplayName("GIVEN no records WHEN the tail is asked for THEN genesis is reported")
  void emptyTailIsGenesis() {
    assertThat(new ChainedAuditLogStore(delegate).tail()).isEqualTo(AuditChain.GENESIS);
  }

  @Test
  @DisplayName("GIVEN a null record WHEN saved THEN nothing is written")
  void nullIsIgnored() {
    new ChainedAuditLogStore(delegate).save(null);

    assertThat(written).isEmpty();
  }
}
