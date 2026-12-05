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

    TraceContext.TraceIds ids = TraceContext.resolve(request);
    assertThat(ids.traceId()).isEqualTo(TRACE);
    assertThat(ids.spanId()).isNull();
    assertThat(ids.parentSpanId()).isEqualTo(SPAN);
  }

  @Test
  @DisplayName("GIVEN an MDC context WHEN resolved THEN the MDC wins over the header")
  void mdcTakesPrecedence() {
    MDC.put(TraceContext.MDC_TRACE_ID, "aaaaaaaabbbbbbbbccccccccdddddddd");
    MDC.put(TraceContext.MDC_SPAN_ID, "1111111122222222");
    MockHttpServletRequest request = requestWithTraceparent("00-" + TRACE + "-" + SPAN + "-01");

    TraceContext.TraceIds ids = TraceContext.resolve(request);
    assertThat(ids.traceId()).isEqualTo("aaaaaaaabbbbbbbbccccccccdddddddd");
    assertThat(ids.spanId()).isEqualTo("1111111122222222");
    // The header describes a different trace, so its span must not be claimed as our parent.
    assertThat(ids.parentSpanId()).isNull();
  }

  @Test
  @DisplayName("GIVEN no header and no MDC WHEN resolved THEN both are null")
  void missingContextResolvesToNull() {
    MockHttpServletRequest request = requestWithTraceparent(null);

    TraceContext.TraceIds ids = TraceContext.resolve(request);
    assertThat(ids.traceId()).isNull();
    assertThat(ids.spanId()).isNull();
    assertThat(ids.parentSpanId()).isNull();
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
  @DisplayName("GIVEN only an MDC trace id WHEN resolved THEN the header span is not borrowed")
  void partialMdcDoesNotMixSources() {
    MDC.put(TraceContext.MDC_TRACE_ID, "aaaaaaaabbbbbbbbccccccccdddddddd");
    MockHttpServletRequest request = requestWithTraceparent("00-" + TRACE + "-" + SPAN + "-01");

    TraceContext.TraceIds ids = TraceContext.resolve(request);

    assertThat(ids.traceId()).isEqualTo("aaaaaaaabbbbbbbbccccccccdddddddd");
    assertThat(ids.spanId()).isNull();
    assertThat(ids.parentSpanId()).isNull();
  }

  @Test
  @DisplayName("GIVEN MDC and header agreeing on the trace WHEN resolved THEN the parent is kept")
  void agreeingSourcesKeepTheParent() {
    MDC.put(TraceContext.MDC_TRACE_ID, TRACE);
    MDC.put(TraceContext.MDC_SPAN_ID, "1111111122222222");
    MockHttpServletRequest request = requestWithTraceparent("00-" + TRACE + "-" + SPAN + "-01");

    TraceContext.TraceIds ids = TraceContext.resolve(request);

    assertThat(ids.traceId()).isEqualTo(TRACE);
    assertThat(ids.spanId()).isEqualTo("1111111122222222");
    assertThat(ids.parentSpanId()).isEqualTo(SPAN);
  }

  @Test
  @DisplayName("GIVEN an invalid MDC value WHEN resolved THEN the header is used instead")
  void invalidMdcFallsThroughToTheHeader() {
    MDC.put(TraceContext.MDC_TRACE_ID, "not-a-trace-id");
    MockHttpServletRequest request = requestWithTraceparent("00-" + TRACE + "-" + SPAN + "-01");

    TraceContext.TraceIds ids = TraceContext.resolve(request);

    assertThat(ids.traceId()).isEqualTo(TRACE);
    assertThat(ids.parentSpanId()).isEqualTo(SPAN);
  }

  @Test
  @DisplayName("GIVEN a repeated resolution WHEN pinned THEN the same ids are returned")
  void resolvedIdsArePinned() {
    MockHttpServletRequest request = requestWithTraceparent("00-" + TRACE + "-" + SPAN + "-01");

    TraceContext.TraceIds first = TraceContext.resolveAndPin(request);
    MDC.put(TraceContext.MDC_TRACE_ID, "aaaaaaaabbbbbbbbccccccccdddddddd");
    TraceContext.TraceIds second = TraceContext.resolveAndPin(request);

    assertThat(second).isSameAs(first);
  }

  @Test
  @DisplayName("GIVEN an unsupported traceparent version WHEN parsed THEN it is rejected")
  void unsupportedVersionIsRejected() {
    assertThat(TraceContext.parseTraceparent("ff-" + TRACE + "-" + SPAN + "-01")).isNull();
    assertThat(TraceContext.parseTraceparent("0-" + TRACE + "-" + SPAN + "-01")).isNull();
  }

  @Test
  @DisplayName("GIVEN bad flags WHEN parsed THEN the header is rejected")
  void invalidFlagsAreRejected() {
    assertThat(TraceContext.parseTraceparent("00-" + TRACE + "-" + SPAN + "-zz")).isNull();
  }

  @Test
  @DisplayName("GIVEN extra trailing fields WHEN parsed THEN the first four are used")
  void trailingFieldsAreIgnored() {
    String[] parts = TraceContext.parseTraceparent("00-" + TRACE + "-" + SPAN + "-01-extra");

    assertThat(parts).containsExactly(TRACE, SPAN);
  }

  @Test
  @DisplayName("GIVEN a null request WHEN resolved THEN nothing is thrown")
  void nullRequestIsSafe() {
    assertThat(TraceContext.resolve(null).traceId()).isNull();
    assertThat(TraceContext.resolveAndPin(null).traceId()).isNull();
  }
}
