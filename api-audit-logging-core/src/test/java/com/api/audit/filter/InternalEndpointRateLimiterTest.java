package com.api.audit.filter;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class InternalEndpointRateLimiterTest {

  @Test
  @DisplayName("GIVEN a limit of three WHEN four requests arrive THEN the fourth is refused")
  void refusesPastTheLimit() {
    InternalEndpointRateLimiter limiter = new InternalEndpointRateLimiter(3, 60_000, 100);
    long now = 1_000L;

    assertThat(limiter.tryAcquire("caller", now)).isTrue();
    assertThat(limiter.tryAcquire("caller", now)).isTrue();
    assertThat(limiter.tryAcquire("caller", now)).isTrue();
    assertThat(limiter.tryAcquire("caller", now)).isFalse();
  }

  @Test
  @DisplayName("GIVEN a caller over the limit WHEN the window passes THEN it is allowed again")
  void allowsAgainAfterTheWindow() {
    InternalEndpointRateLimiter limiter = new InternalEndpointRateLimiter(1, 1_000, 100);
    long now = 1_000L;
    assertThat(limiter.tryAcquire("caller", now)).isTrue();
    assertThat(limiter.tryAcquire("caller", now)).isFalse();

    assertThat(limiter.tryAcquire("caller", now + 1_000)).isTrue();
  }

  @Test
  @DisplayName("GIVEN two callers WHEN one exhausts its limit THEN the other is unaffected")
  void limitsArePerCaller() {
    InternalEndpointRateLimiter limiter = new InternalEndpointRateLimiter(1, 60_000, 100);
    long now = 1_000L;

    assertThat(limiter.tryAcquire("a", now)).isTrue();
    assertThat(limiter.tryAcquire("a", now)).isFalse();
    assertThat(limiter.tryAcquire("b", now)).isTrue();
  }

  @Test
  @DisplayName("GIVEN more callers than the cap WHEN tracked THEN the map stays bounded")
  void trackedCallersAreBounded() {
    InternalEndpointRateLimiter limiter = new InternalEndpointRateLimiter(1, 60_000, 10);
    long now = 1_000L;

    for (int i = 0; i < 50; i++) {
      limiter.tryAcquire("caller-" + i, now);
    }

    assertThat(limiter.trackedCallers()).isLessThanOrEqualTo(10);
  }

  @Test
  @DisplayName("GIVEN a refused caller WHEN asking when to retry THEN it is at least one second")
  void reportsRetryAfter() {
    InternalEndpointRateLimiter limiter = new InternalEndpointRateLimiter(1, 60_000, 10);
    long now = 1_000L;
    limiter.tryAcquire("caller", now);

    assertThat(limiter.retryAfterSeconds("caller", now)).isEqualTo(60);
    assertThat(limiter.retryAfterSeconds("unknown", now)).isEqualTo(1);
  }

  @Test
  @DisplayName("GIVEN a nonsensical configuration WHEN created THEN it still behaves")
  void toleratesBadConfiguration() {
    InternalEndpointRateLimiter limiter = new InternalEndpointRateLimiter(0, 0, 0);

    assertThat(limiter.tryAcquire("caller", 1L)).isTrue();
    assertThat(limiter.tryAcquire("caller", 1L)).isFalse();
    assertThat(limiter.trackedCallers()).isEqualTo(1);
  }
}
