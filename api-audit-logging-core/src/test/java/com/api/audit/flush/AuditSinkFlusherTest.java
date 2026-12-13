package com.api.audit.flush;

import static org.assertj.core.api.Assertions.assertThat;

import com.api.audit.spi.AuditFlushable;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AuditSinkFlusherTest {

  /** Records how often it was flushed, and how much it is holding. */
  private static final class FakeSink implements AuditFlushable {
    private final AtomicInteger flushes = new AtomicInteger();
    private final int buffered;
    private final boolean fail;

    private FakeSink(int buffered, boolean fail) {
      this.buffered = buffered;
      this.fail = fail;
    }

    @Override
    public void flush() {
      flushes.incrementAndGet();
      if (fail) {
        throw new IllegalStateException("sink down");
      }
    }

    @Override
    public int buffered() {
      return buffered;
    }
  }

  @Test
  @DisplayName("GIVEN buffered sinks WHEN the timer ticks THEN each is flushed")
  void flushesOnATimer() throws Exception {
    FakeSink first = new FakeSink(3, false);
    FakeSink second = new FakeSink(2, false);
    try (AuditSinkFlusher flusher = new AuditSinkFlusher(List.of(first, second), 20)) {
      Thread.sleep(120);
      assertThat(first.flushes.get()).isGreaterThan(0);
      assertThat(second.flushes.get()).isGreaterThan(0);
    }
  }

  @Test
  @DisplayName("GIVEN a sink that fails WHEN it is flushed THEN the others still are")
  void aFailingSinkDoesNotStopTheOthers() throws Exception {
    FakeSink failing = new FakeSink(1, true);
    FakeSink healthy = new FakeSink(1, false);
    try (AuditSinkFlusher flusher = new AuditSinkFlusher(List.of(failing, healthy), 20)) {
      Thread.sleep(120);
      assertThat(healthy.flushes.get()).isGreaterThan(0);
    }
  }

  @Test
  @DisplayName("GIVEN a failing sink WHEN the timer keeps ticking THEN it is retried")
  void aFailingSinkIsRetried() throws Exception {
    FakeSink failing = new FakeSink(1, true);
    try (AuditSinkFlusher flusher = new AuditSinkFlusher(List.of(failing), 20)) {
      Thread.sleep(150);
      // A flusher that stopped after one bad tick would leave the records behind it unprotected.
      assertThat(failing.flushes.get()).isGreaterThan(1);
    }
  }

  @Test
  @DisplayName("GIVEN buffered sinks WHEN asked THEN the total buffered count is reported")
  void reportsTheBufferedTotal() {
    try (AuditSinkFlusher flusher =
        new AuditSinkFlusher(List.of(new FakeSink(3, false), new FakeSink(4, false)), 10_000)) {
      assertThat(flusher.buffered()).isEqualTo(7);
    }
  }

  @Test
  @DisplayName("GIVEN no sinks WHEN created THEN it is harmless")
  void handlesNoSinks() {
    try (AuditSinkFlusher flusher = new AuditSinkFlusher(List.of(), 10_000)) {
      assertThat(flusher.buffered()).isZero();
    }
  }

  @Test
  @DisplayName("GIVEN a flusher WHEN closed THEN its thread stops")
  void closeStopsTheThread() throws Exception {
    FakeSink sink = new FakeSink(0, false);
    AuditSinkFlusher flusher = new AuditSinkFlusher(List.of(sink), 20);
    Thread.sleep(80);
    flusher.close();
    int afterClose = sink.flushes.get();
    Thread.sleep(120);

    assertThat(sink.flushes.get()).isEqualTo(afterClose);
  }
}
