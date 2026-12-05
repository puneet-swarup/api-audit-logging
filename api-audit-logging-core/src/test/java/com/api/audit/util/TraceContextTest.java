package com.api.audit.util;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;

class TraceContextTest {

  private static final String TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";
  private static final String SPAN = "00f067aa0ba902b7";

  @AfterEach
  void clearMdc() {
    MDC.clear();
  }

  private MockHttpServletRequest requestWithTraceparent(String value) {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders");
    if (value != null) {
      request.addHeader(TraceContext.TRACEPARENT_HEADER, value);
    }
    return request;
  }

  @Test
  @DisplayName("GIVEN a valid traceparent WHEN resolved THEN both identifiers are read")
  void parsesAValidTraceparent() {
    MockHttpServletRequest request = requestWithTraceparent("00-" + TRACE + "-" + SPAN + "-01");

    assertThat(TraceContext.traceId(request)).isEqualTo(TRACE);
    assertThat(TraceContext.spanId(request)).isEqualTo(SPAN);
  }

  @Test
  @DisplayName("GIVEN an MDC context WHEN resolved THEN the MDC wins over the header")
  void mdcTakesPrecedence() {
    MDC.put(TraceContext.MDC_TRACE_ID, "aaaaaaaabbbbbbbbccccccccdddddddd");
    MDC.put(TraceContext.MDC_SPAN_ID, "1111111122222222");
    MockHttpServletRequest request = requestWithTraceparent("00-" + TRACE + "-" + SPAN + "-01");

    assertThat(TraceContext.traceId(request)).isEqualTo("aaaaaaaabbbbbbbbccccccccdddddddd");
    assertThat(TraceContext.spanId(request)).isEqualTo("1111111122222222");
  }

  @Test
  @DisplayName("GIVEN no header and no MDC WHEN resolved THEN both are null")
  void missingContextResolvesToNull() {
    MockHttpServletRequest request = requestWithTraceparent(null);

    assertThat(TraceContext.traceId(request)).isNull();
    assertThat(TraceContext.spanId(request)).isNull();
  }

  @Test
  @DisplayName("GIVEN an all-zero trace id WHEN parsed THEN it is rejected")
  void allZeroTraceIdIsRejected() {
    assertThat(TraceContext.parseTraceparent("00-" + "0".repeat(32) + "-" + SPAN + "-01")).isNull();
  }

  @Test
  @DisplayName("GIVEN an all-zero span id WHEN parsed THEN it is rejected")
  void allZeroSpanIdIsRejected() {
    assertThat(TraceContext.parseTraceparent("00-" + TRACE + "-" + "0".repeat(16) + "-01")).isNull();
  }

  @Test
  @DisplayName("GIVEN a wrong-length trace id WHEN parsed THEN it is rejected")
  void wrongLengthIsRejected() {
    assertThat(TraceContext.parseTraceparent("00-abc-" + SPAN + "-01")).isNull();
  }

  @Test
  @DisplayName("GIVEN non-hex characters WHEN parsed THEN it is rejected")
  void nonHexIsRejected() {
    assertThat(TraceContext.parseTraceparent("00-" + "z".repeat(32) + "-" + SPAN + "-01")).isNull();
  }

  @Test
  @DisplayName("GIVEN uppercase hex WHEN parsed THEN it is normalised to lowercase")
  void uppercaseIsNormalised() {
    String[] parts = TraceContext.parseTraceparent("00-" + TRACE.toUpperCase() + "-" + SPAN.toUpperCase() + "-01");

    assertThat(parts).containsExactly(TRACE, SPAN);
  }

  @Test
  @DisplayName("GIVEN a header with too few fields WHEN parsed THEN it is rejected")
  void shortHeaderIsRejected() {
    assertThat(TraceContext.parseTraceparent("00-" + TRACE)).isNull();
  }

  @Test
  @DisplayName("GIVEN a null request WHEN resolved THEN nothing is thrown")
  void nullRequestIsSafe() {
    assertThat(TraceContext.traceId(null)).isNull();
    assertThat(TraceContext.spanId(null)).isNull();
  }
}
