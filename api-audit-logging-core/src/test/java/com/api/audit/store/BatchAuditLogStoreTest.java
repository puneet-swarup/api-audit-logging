package com.api.audit.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.api.audit.model.AuditLogRecord;
import com.api.audit.spi.AuditLogStore;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BatchAuditLogStoreTest {

  /** Records what the delegate was asked to write. */
  private static final class RecordingStore implements AuditLogStore {

    private final List<List<AuditLogRecord>> batches =
        java.util.Collections.synchronizedList(new ArrayList<>());
    private final List<AuditLogRecord> singles =
        java.util.Collections.synchronizedList(new ArrayList<>());
    private RuntimeException failure;

    @Override
    public void save(AuditLogRecord record) {
      singles.add(record);
    }

    private final java.util.concurrent.atomic.AtomicInteger writeCalls =
        new java.util.concurrent.atomic.AtomicInteger();

    @Override
    public void saveAll(List<AuditLogRecord> records) {
      writeCalls.incrementAndGet();
      if (failure != null) {
        throw failure;
      }
      batches.add(new ArrayList<>(records));
    }
  }

  private AuditLogRecord record(String correlationId) {
    return AuditLogRecord.builder()
        .serviceName("test")
        .type("INCOMING")
        .correlationId(correlationId)
        .timestamp(LocalDateTime.now())
        .build();
  }

  @Test
  @DisplayName("GIVEN a full batch WHEN saved THEN the delegate receives one call for the group")
  void flushesWhenTheBatchIsFull() {
    RecordingStore delegate = new RecordingStore();
    BatchAuditLogStore store = new BatchAuditLogStore(delegate, 3, 60_000);

    store.save(record("a"));
    store.save(record("b"));
    store.save(record("c"));

    assertThat(delegate.batches).hasSize(1);
    assertThat(delegate.batches.get(0)).hasSize(3);
    assertThat(delegate.singles).isEmpty();
    store.close();
  }

  @Test
  @DisplayName("GIVEN fewer records than the batch WHEN saved THEN nothing is written yet")
  void buffersBelowTheBatchSize() {
    RecordingStore delegate = new RecordingStore();
    BatchAuditLogStore store = new BatchAuditLogStore(delegate, 5, 60_000);

    store.save(record("a"));
    store.save(record("b"));

    assertThat(delegate.batches).isEmpty();
    assertThat(store.bufferedCount()).isEqualTo(2);
    store.close();
    assertThat(delegate.batches).hasSize(1);
  }

  @Test
  @DisplayName("GIVEN buffered records WHEN the interval elapses THEN they are written")
  void flushesOnTheInterval() throws InterruptedException {
    RecordingStore delegate = new RecordingStore();
    BatchAuditLogStore store = new BatchAuditLogStore(delegate, 100, 20);

    store.save(record("a"));

    long deadline = System.currentTimeMillis() + 2_000;
    while (delegate.batches.isEmpty() && System.currentTimeMillis() < deadline) {
      Thread.sleep(10);
    }

    assertThat(delegate.batches).hasSize(1);
    store.close();
  }

  @Test
  @DisplayName("GIVEN buffered records WHEN the store is closed THEN they are written")
  void closeFlushes() {
    RecordingStore delegate = new RecordingStore();
    BatchAuditLogStore store = new BatchAuditLogStore(delegate, 100, 60_000);
    store.save(record("a"));

    store.close();

    assertThat(delegate.batches).hasSize(1);
    assertThat(delegate.batches.get(0)).hasSize(1);
  }

  @Test
  @DisplayName("GIVEN a delegate that fails WHEN a batch is written THEN nothing is thrown")
  void delegateFailureDoesNotPropagate() {
    RecordingStore delegate = new RecordingStore();
    delegate.failure = new IllegalStateException("database is down");
    BatchAuditLogStore store = new BatchAuditLogStore(delegate, 1, 60_000);

    assertThatCode(() -> store.save(record("a"))).doesNotThrowAnyException();
    store.close();
  }

  @Test
  @DisplayName("GIVEN a group WHEN saveAll is called THEN it reaches the delegate in one batch")
  void saveAllPassesTheGroupThrough() {
    RecordingStore delegate = new RecordingStore();
    BatchAuditLogStore store = new BatchAuditLogStore(delegate, 100, 60_000);

    store.saveAll(List.of(record("a"), record("b"), record("c")));

    assertThat(delegate.batches).hasSize(1);
    assertThat(delegate.batches.get(0)).hasSize(3);
    store.close();
  }

  @Test
  @DisplayName("GIVEN a closed store WHEN a record is saved THEN it is written straight through")
  void saveAfterCloseWritesThrough() {
    RecordingStore delegate = new RecordingStore();
    BatchAuditLogStore store = new BatchAuditLogStore(delegate, 100, 60_000);
    store.close();

    store.save(record("late"));

    assertThat(delegate.batches).hasSize(1);
    assertThat(delegate.batches.get(0)).hasSize(1);
  }

  @Test
  @DisplayName("GIVEN a closed store WHEN closed again THEN nothing is written twice")
  void closeIsIdempotent() {
    RecordingStore delegate = new RecordingStore();
    BatchAuditLogStore store = new BatchAuditLogStore(delegate, 100, 60_000);
    store.save(record("a"));

    store.close();
    store.close();

    assertThat(delegate.writeCalls).hasValue(1);
    assertThat(delegate.batches).hasSize(1);
    assertThat(delegate.batches.get(0)).hasSize(1);
  }

  @Test
  @DisplayName("GIVEN concurrent writers WHEN all finish THEN every record is written exactly once")
  void concurrentSavesAreNotLostOrDuplicated() throws InterruptedException {
    RecordingStore delegate = new RecordingStore();
    BatchAuditLogStore store = new BatchAuditLogStore(delegate, 10, 5);
    int threads = 8;
    int perThread = 50;
    Thread[] workers = new Thread[threads];
    for (int i = 0; i < threads; i++) {
      final int index = i;
      workers[i] =
          new Thread(
              () -> {
                for (int j = 0; j < perThread; j++) {
                  store.save(record("t" + index + "-" + j));
                }
              });
      workers[i].start();
    }
    for (Thread worker : workers) {
      worker.join();
    }
    store.close();

    List<String> written = new ArrayList<>();
    synchronized (delegate.batches) {
      for (List<AuditLogRecord> batch : delegate.batches) {
        batch.forEach(r -> written.add(r.getCorrelationId()));
      }
    }
    synchronized (delegate.singles) {
      delegate.singles.forEach(r -> written.add(r.getCorrelationId()));
    }
    // Identity, not just count: a duplicate plus a loss must not cancel out.
    assertThat(written).hasSize(threads * perThread);
    assertThat(written).doesNotHaveDuplicates();
    assertThat(store.bufferedCount()).isZero();
  }

  @Test
  @DisplayName("GIVEN an empty group WHEN saveAll is called THEN the delegate is not called")
  void emptyGroupIsIgnored() {
    RecordingStore delegate = new RecordingStore();
    BatchAuditLogStore store = new BatchAuditLogStore(delegate, 100, 60_000);

    store.saveAll(List.of());

    assertThat(delegate.batches).isEmpty();
    store.close();
  }
}
