package com.api.audit.filter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.api.audit.config.AuditLoggingProperties;
import com.api.audit.context.CorrelationContext;
import com.api.audit.event.ApiLogEvent;
import com.api.audit.policy.AnnotationAuditPolicy;
import com.api.audit.policy.AuditDecisionEngine;
import com.api.audit.policy.PathAuditPolicy;
import com.api.audit.policy.SamplingStrategy;
import com.api.audit.spi.NoOpAuditMetrics;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@ExtendWith(MockitoExtension.class)
class IncomingLoggingFilterTest {

  @Mock private ApplicationEventPublisher publisher;
  @Mock private FilterChain chain;
  private IncomingLoggingFilter filter;

  private final String appName = "TestApp";

  @BeforeEach
  void setUp() {
    filter = buildFilter(new AuditLoggingProperties());
    MDC.clear();
  }

  /**
   * Builds a filter whose decision engine contains the annotation policy plus a path policy derived
   * from the supplied properties. Existing tests keep exercising the annotation flow by setting the
   * {@code AUDIT_LOG_ENABLED} request attribute; the path policy is disabled by default.
   */
  private IncomingLoggingFilter buildFilter(AuditLoggingProperties properties) {
    AnnotationAuditPolicy annotation =
        new AnnotationAuditPolicy(properties.getPolicies().getAnnotation().isEnabled());
    PathAuditPolicy path = new PathAuditPolicy(properties);
    AuditDecisionEngine engine = new AuditDecisionEngine(java.util.List.of(annotation, path));
    SamplingStrategy sampling =
        new SamplingStrategy(
            properties.getSampling().isEnabled(),
            properties.getSampling().getSampleRate(),
            properties.getSampling().isAlwaysCaptureErrors());
    return new IncomingLoggingFilter(
        publisher, appName, properties, engine, sampling, new NoOpAuditMetrics());
  }

  @Test
  @DisplayName(
      "GIVEN correlation ID header provided WHEN request processed THEN use provided CID and clear after")
  void testDoFilterInternal_WithCid() throws ServletException, IOException {
    // ARRANGE
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.addHeader(CorrelationContext.CORRELATION_ID_HEADER, "FIXED-CID-123");
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();

    // We must verify MDC *inside* the filter chain because it is cleared in finally
    doAnswer(
            invocation -> {
              // ASSERT: Check MDC while the filter is still executing the chain
              assertEquals("FIXED-CID-123", MDC.get(CorrelationContext.CORRELATION_ID_HEADER));
              return null;
            })
        .when(chain)
        .doFilter(any(), any());

    // ACT
    filter.doFilterInternal(request, response, chain);

    // ASSERT: Verify MDC is cleared after the filter finishes
    assertNull(
        MDC.get(CorrelationContext.CORRELATION_ID_HEADER), "MDC should be cleared after filter");

    // Verify that logic for audit event publishing was also covered
    // (If you set AUDIT_LOG_ENABLED as discussed in previous tests)
  }

  @Test
  @DisplayName("GIVEN NO correlation ID header WHEN request processed THEN generate UUID CID")
  void testDoFilterInternal_NoCid() throws ServletException, IOException {
    // ARRANGE
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();

    // Explicitly match the wrappers created inside the filter
    doAnswer(
            invocation -> {
              String generatedCid = MDC.get(CorrelationContext.CORRELATION_ID_HEADER);

              // ASSERT inside the lambda
              assertNotNull(generatedCid, "MDC Correlation ID should have been generated");
              assertTrue(generatedCid.length() > 30, "Should be a valid UUID string");
              return null;
            })
        .when(chain)
        .doFilter(any(HttpServletRequest.class), any(HttpServletResponse.class));

    // ACT
    filter.doFilterInternal(request, response, chain);

    // ASSERT after filter
    assertNull(
        MDC.get(CorrelationContext.CORRELATION_ID_HEADER), "MDC must be cleared in finally block");
  }

  @Test
  @DisplayName(
      "GIVEN AUDIT_LOG_ENABLED attribute is null WHEN request processed THEN do not publish event (Branch Coverage)")
  void testDoFilterInternal_AuditDisabled() throws ServletException, IOException {
    MockHttpServletRequest request = new MockHttpServletRequest();
    // Do NOT set request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();

    filter.doFilterInternal(request, response, chain);

    verify(publisher, never()).publishEvent(any(ApiLogEvent.class));
    assertNull(MDC.get(CorrelationContext.CORRELATION_ID_HEADER));
  }

  @Test
  @DisplayName(
      "GIVEN Audit Enabled WHEN filter runs THEN verify correlationId is populated in the event")
  void testCorrelationIdPopulation() throws ServletException, IOException {
    // ARRANGE
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.addHeader(CorrelationContext.CORRELATION_ID_HEADER, "TEST-CID-123");
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();

    // Capture the event
    ArgumentCaptor<ApiLogEvent> eventCaptor = ArgumentCaptor.forClass(ApiLogEvent.class);

    // ACT
    filter.doFilterInternal(request, response, chain);

    // ASSERT
    verify(publisher).publishEvent(eventCaptor.capture());
    ApiLogEvent capturedEvent = eventCaptor.getValue();

    // Java Record accessor usage: capturedEvent.log()
    assertNotNull(capturedEvent.record());
    assertEquals("TEST-CID-123", capturedEvent.record().getCorrelationId());
  }

  @Test
  @DisplayName("GIVEN a traceparent header WHEN audited THEN the record carries trace and span")
  void traceIdentifiersAreRecorded() throws ServletException, IOException {
    filter = buildFilter(new AuditLoggingProperties());
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/traced");
    request.addHeader("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();
    ArgumentCaptor<ApiLogEvent> eventCaptor = ArgumentCaptor.forClass(ApiLogEvent.class);

    filter.doFilterInternal(request, response, chain);

    verify(publisher).publishEvent(eventCaptor.capture());
    assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", eventCaptor.getValue().record().getTraceId());
    assertEquals("00f067aa0ba902b7", eventCaptor.getValue().record().getParentSpanId());
    assertNull(eventCaptor.getValue().record().getSpanId());
  }

  @Test
  @DisplayName("GIVEN no trace context WHEN audited THEN the identifiers are null")
  void missingTraceContextLeavesNulls() throws ServletException, IOException {
    filter = buildFilter(new AuditLoggingProperties());
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/untraced");
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();
    ArgumentCaptor<ApiLogEvent> eventCaptor = ArgumentCaptor.forClass(ApiLogEvent.class);

    filter.doFilterInternal(request, response, chain);

    verify(publisher).publishEvent(eventCaptor.capture());
    assertNull(eventCaptor.getValue().record().getTraceId());
    assertNull(eventCaptor.getValue().record().getSpanId());
    assertNull(eventCaptor.getValue().record().getParentSpanId());
  }

  @Test
  @DisplayName("GIVEN a request body over the limit WHEN the app reads it THEN a prefix is kept")
  void bodyOverTheLimitKeepsAPrefix() throws ServletException, IOException {
    AuditLoggingProperties properties = new AuditLoggingProperties();
    properties.getCapture().setMaxBodySize(5);
    filter = buildFilter(properties);
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/limited");
    request.setContentType("application/json");
    request.setContent(
        "{\"message\":\"too-large\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();
    ArgumentCaptor<ApiLogEvent> eventCaptor = ArgumentCaptor.forClass(ApiLogEvent.class);
    // The application reads its body, which is what drives the tee.
    doAnswer(
            invocation -> {
              HttpServletRequest passed = invocation.getArgument(0);
              passed.getInputStream().readAllBytes();
              return null;
            })
        .when(chain)
        .doFilter(any(), any());

    filter.doFilterInternal(request, response, chain);

    verify(publisher).publishEvent(eventCaptor.capture());
    String capturedBody = eventCaptor.getValue().record().getRequestBody();
    assertTrue(capturedBody.startsWith("{\"mes"));
    assertTrue(capturedBody.contains("[TRUNCATED: request body was at least"));
  }

  @Test
  @DisplayName("GIVEN a response over the limit WHEN audited THEN the copy is capped and marked")
  void oversizedResponseIsCappedAndMarked() throws ServletException, IOException {
    AuditLoggingProperties properties = new AuditLoggingProperties();
    properties.getCapture().setMaxBodySize(10);
    filter = buildFilter(properties);
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/big");
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();
    ArgumentCaptor<ApiLogEvent> eventCaptor = ArgumentCaptor.forClass(ApiLogEvent.class);
    doAnswer(
            invocation -> {
              HttpServletResponse passed = invocation.getArgument(1);
              passed.setContentType("application/json");
              passed.getWriter().write("0123456789ABCDEFGHIJ");
              return null;
            })
        .when(chain)
        .doFilter(any(), any());

    filter.doFilterInternal(request, response, chain);

    verify(publisher).publishEvent(eventCaptor.capture());
    String capturedBody = eventCaptor.getValue().record().getResponseBody();
    assertTrue(capturedBody.startsWith("0123456789"));
    assertTrue(capturedBody.contains("[TRUNCATED:"));
    // The client receives the whole body, not the audit copy.
    assertEquals(
        "0123456789ABCDEFGHIJ",
        new String(response.getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8));
  }

  @Test
  @DisplayName("GIVEN a request without a declared length WHEN the app reads it THEN the body is captured")
  void undeclaredLengthBodyIsCaptured() throws ServletException, IOException {
    AuditLoggingProperties properties = new AuditLoggingProperties();
    filter = buildFilter(properties);
    // Report no declared length, the way a chunked or HTTP/2 request arrives.
    MockHttpServletRequest request =
        new MockHttpServletRequest("POST", "/api/v1/upload") {
          @Override
          public long getContentLengthLong() {
            return -1L;
          }

          @Override
          public int getContentLength() {
            return -1;
          }
        };
    request.setContentType("application/json");
    request.setContent("{\"chunked\":true}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();
    ArgumentCaptor<ApiLogEvent> eventCaptor = ArgumentCaptor.forClass(ApiLogEvent.class);
    doAnswer(
            invocation -> {
              HttpServletRequest passed = invocation.getArgument(0);
              passed.getInputStream().readAllBytes();
              return null;
            })
        .when(chain)
        .doFilter(any(), any());

    filter.doFilterInternal(request, response, chain);

    verify(publisher).publishEvent(eventCaptor.capture());
    assertEquals("{\"chunked\":true}", eventCaptor.getValue().record().getRequestBody());
  }

  @Test
  @DisplayName("GIVEN a small form body WHEN audited THEN it is recorded from the parameter map")
  void formEncodedBodyIsRecorded() throws ServletException, IOException {
    AuditLoggingProperties properties = new AuditLoggingProperties();
    filter = buildFilter(properties);
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/form");
    request.setContentType("application/x-www-form-urlencoded");
    // A declared length under the cap keeps the request off the tee path, which is the case this test
    // is about: the container parses the parameters and the record is rebuilt from them.
    request.setContent("user=puneet".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    request.addParameter("user", "puneet");
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();
    ArgumentCaptor<ApiLogEvent> eventCaptor = ArgumentCaptor.forClass(ApiLogEvent.class);

    filter.doFilterInternal(request, response, chain);

    verify(publisher).publishEvent(eventCaptor.capture());
    assertEquals("user=puneet", eventCaptor.getValue().record().getRequestBody());
  }

  @Test
  @DisplayName("GIVEN an oversized form body WHEN audited THEN the cap still applies")
  void oversizedFormBodyIsCapped() throws ServletException, IOException {
    AuditLoggingProperties properties = new AuditLoggingProperties();
    properties.getCapture().setMaxBodySize(4);
    filter = buildFilter(properties);
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/form");
    request.setContentType("application/x-www-form-urlencoded");
    request.setContent("user=puneet&role=admin".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    request.addParameter("user", "puneet");
    request.addParameter("role", "admin");
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();
    ArgumentCaptor<ApiLogEvent> eventCaptor = ArgumentCaptor.forClass(ApiLogEvent.class);
    doAnswer(
            invocation -> {
              HttpServletRequest passed = invocation.getArgument(0);
              passed.getInputStream().readAllBytes();
              return null;
            })
        .when(chain)
        .doFilter(any(), any());

    filter.doFilterInternal(request, response, chain);

    verify(publisher).publishEvent(eventCaptor.capture());
    String capturedBody = eventCaptor.getValue().record().getRequestBody();
    assertTrue(capturedBody.contains("[TRUNCATED: request body was at least"));
    assertFalse(capturedBody.contains("role=admin"));
  }

  @Test
  @DisplayName("GIVEN a tee'd body the app never reads WHEN audited THEN the marker says so")
  void unreadTeeBodyIsMarked() throws ServletException, IOException {
    AuditLoggingProperties properties = new AuditLoggingProperties();
    properties.getCapture().setMaxBodySize(4);
    filter = buildFilter(properties);
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/big");
    request.setContentType("application/json");
    request.setContent("{\"big\":\"payload\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();
    ArgumentCaptor<ApiLogEvent> eventCaptor = ArgumentCaptor.forClass(ApiLogEvent.class);

    filter.doFilterInternal(request, response, chain);

    verify(publisher).publishEvent(eventCaptor.capture());
    assertEquals(
        "[REQUEST BODY NOT CAPTURED: no body bytes passed through the audit wrapper]",
        eventCaptor.getValue().record().getRequestBody());
  }

  @Test
  @DisplayName("GIVEN a request body exactly at the limit WHEN audited THEN it is still captured")
  void bodyAtTheLimitIsCaptured() throws ServletException, IOException {
    String body = "{\"k\":\"0123456789\"}";
    AuditLoggingProperties properties = new AuditLoggingProperties();
    properties.getCapture().setMaxBodySize(body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
    filter = buildFilter(properties);
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/exact");
    request.setContentType("application/json");
    request.setContent(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();
    ArgumentCaptor<ApiLogEvent> eventCaptor = ArgumentCaptor.forClass(ApiLogEvent.class);

    filter.doFilterInternal(request, response, chain);

    verify(publisher).publishEvent(eventCaptor.capture());
    assertEquals(body, eventCaptor.getValue().record().getRequestBody());
  }

  @Test
  @DisplayName("GIVEN a request that fails after writing a body WHEN audited THEN the body is delivered")
  void failingRequestStillDeliversItsBody() throws ServletException, IOException {
    AuditLoggingProperties properties = new AuditLoggingProperties();
    filter = buildFilter(properties);
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/boom");
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();
    ArgumentCaptor<ApiLogEvent> eventCaptor = ArgumentCaptor.forClass(ApiLogEvent.class);
    doAnswer(
            invocation -> {
              HttpServletResponse passed = invocation.getArgument(1);
              passed.setContentType("application/json");
              passed.getWriter().write("{\"partial\":true}");
              throw new ServletException("boom");
            })
        .when(chain)
        .doFilter(any(), any());

    assertThrows(ServletException.class, () -> filter.doFilterInternal(request, response, chain));

    verify(publisher).publishEvent(eventCaptor.capture());
    assertEquals("INCOMING_ERROR", eventCaptor.getValue().record().getType());
    assertEquals(
        "{\"partial\":true}",
        new String(response.getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8));
  }

  @Test
  @DisplayName("GIVEN a PATCH request WHEN audited THEN its body is captured")
  void patchBodyIsCaptured() throws ServletException, IOException {
    AuditLoggingProperties properties = new AuditLoggingProperties();
    filter = buildFilter(properties);
    MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/api/v1/things/1");
    request.setContentType("application/json");
    request.setContent("{\"a\":1}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();
    ArgumentCaptor<ApiLogEvent> eventCaptor = ArgumentCaptor.forClass(ApiLogEvent.class);

    filter.doFilterInternal(request, response, chain);

    verify(publisher).publishEvent(eventCaptor.capture());
    assertEquals("{\"a\":1}", eventCaptor.getValue().record().getRequestBody());
  }

  @Test
  @DisplayName("GIVEN the wrapper is installed WHEN the app writes via getWriter THEN it is delivered")
  void writerBodyReachesTheClientWhenNotAudited() throws ServletException, IOException {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/plain");
    MockHttpServletResponse response = new MockHttpServletResponse();
    ArgumentCaptor<HttpServletResponse> responseCaptor =
        ArgumentCaptor.forClass(HttpServletResponse.class);
    doAnswer(
            invocation -> {
              HttpServletResponse passed = invocation.getArgument(1);
              passed.getWriter().write("delivered");
              return null;
            })
        .when(chain)
        .doFilter(any(), any());

    filter.doFilterInternal(request, response, chain);

    verify(chain).doFilter(any(), responseCaptor.capture());
    assertTrue(responseCaptor.getValue() instanceof CappedCachingResponseWrapper);
    verify(publisher, never()).publishEvent(any(ApiLogEvent.class));
    assertEquals(
        "delivered",
        new String(response.getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8));
  }

  @Test
  @DisplayName("GIVEN path is excluded WHEN filter runs THEN request passes without audit capture")
  void excludedPathSkipsInboundAuditCapture() throws ServletException, IOException {
    AuditLoggingProperties properties = new AuditLoggingProperties();
    properties.getCapture().getExcludedPaths().add("/actuator/**");
    filter = buildFilter(properties);
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/health");
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();

    filter.doFilter(request, response, chain);

    verify(chain).doFilter(request, response);
    verify(publisher, never()).publishEvent(any(ApiLogEvent.class));
  }

  @Test
  @DisplayName("GIVEN a context path WHEN an excluded path is requested THEN audit capture is skipped")
  void excludedPathMatchesUnderContextPath() throws ServletException, IOException {
    AuditLoggingProperties properties = new AuditLoggingProperties();
    properties.getCapture().getExcludedPaths().add("/actuator/**");
    filter = buildFilter(properties);
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders/actuator/health");
    request.setContextPath("/orders");
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();

    filter.doFilter(request, response, chain);

    verify(chain).doFilter(request, response);
    verify(publisher, never()).publishEvent(any(ApiLogEvent.class));
  }

  @Test
  @DisplayName(
      "GIVEN a context path WHEN an included path is requested THEN audit capture still runs")
  void includedPathMatchesUnderContextPath() throws ServletException, IOException {
    AuditLoggingProperties properties = new AuditLoggingProperties();
    properties
        .getCapture()
        .setIncludedPaths(new java.util.ArrayList<>(java.util.List.of("/api/**")));
    filter = buildFilter(properties);
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders/api/v1/hello");
    request.setContextPath("/orders");
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();

    filter.doFilter(request, response, chain);

    verify(publisher).publishEvent(any(ApiLogEvent.class));
  }

  @Test
  @DisplayName("GIVEN host MDC entries WHEN an audited request completes THEN only the CID is removed")
  void hostMdcEntriesSurviveTheFilter() throws ServletException, IOException {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/hello");
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();
    MDC.put("tenantId", "acme");
    MDC.put(CorrelationContext.CORRELATION_ID_HEADER, "upstream-cid");

    filter.doFilter(request, response, chain);

    org.junit.jupiter.api.Assertions.assertEquals("acme", MDC.get("tenantId"));
    org.junit.jupiter.api.Assertions.assertEquals(
        "upstream-cid", MDC.get(CorrelationContext.CORRELATION_ID_HEADER));
  }

  @Test
  @DisplayName(
      "GIVEN path is outside include list WHEN filter runs THEN request passes without audit capture")
  void nonIncludedPathSkipsInboundAuditCapture() throws ServletException, IOException {
    AuditLoggingProperties properties = new AuditLoggingProperties();
    properties
        .getCapture()
        .setIncludedPaths(new java.util.ArrayList<>(java.util.List.of("/api/**")));
    filter = buildFilter(properties);
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/internal/status");
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();

    filter.doFilter(request, response, chain);

    verify(chain).doFilter(request, response);
    verify(publisher, never()).publishEvent(any(ApiLogEvent.class));
  }

  @Test
  @DisplayName("GIVEN audited request fails WHEN filter exits THEN publishes error metadata")
  void capturesErrorMetadataWhenRequestFails() throws ServletException, IOException {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/fail");
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();
    ArgumentCaptor<ApiLogEvent> eventCaptor = ArgumentCaptor.forClass(ApiLogEvent.class);
    doThrow(new ServletException("Controller failed")).when(chain).doFilter(any(), any());

    assertThrows(ServletException.class, () -> filter.doFilterInternal(request, response, chain));

    verify(publisher).publishEvent(eventCaptor.capture());
    assertEquals("INCOMING_ERROR", eventCaptor.getValue().record().getType());
    assertEquals(ServletException.class.getName(), eventCaptor.getValue().record().getErrorType());
    assertEquals("Controller failed", eventCaptor.getValue().record().getErrorMessage());
  }

  @Test
  @DisplayName("GIVEN sampling rate 0.0 WHEN a success is captured THEN it is not published")
  void samplingDropsSuccessRecord() throws ServletException, IOException {
    AuditLoggingProperties properties = new AuditLoggingProperties();
    properties.getSampling().setEnabled(true);
    properties.getSampling().setSampleRate(0.0);
    properties.getSampling().setAlwaysCaptureErrors(true);
    filter = buildFilter(properties);

    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/sampled");
    request.setAttribute("AUDIT_LOG_ENABLED", true);
    MockHttpServletResponse response = new MockHttpServletResponse();

    filter.doFilterInternal(request, response, chain);

    verify(publisher, never()).publishEvent(any(ApiLogEvent.class));
  }

  @Test
  @DisplayName("GIVEN a malicious correlation ID WHEN processed THEN it is sanitized")
  void correlationIdIsSanitized() {
    String malicious = "abc\ndef\rghi\u0000<script>";
    String sanitized = IncomingLoggingFilter.sanitizeCorrelationId(malicious);
    assertEquals("abcdefghiscript", sanitized);
  }

  @Test
  @DisplayName("GIVEN an over-long correlation ID WHEN sanitized THEN it is clamped to 128 chars")
  void correlationIdIsClamped() {
    String longId = "a".repeat(500);
    String sanitized = IncomingLoggingFilter.sanitizeCorrelationId(longId);
    assertNotNull(sanitized);
    assertEquals(128, sanitized.length());
  }

  @Test
  @DisplayName("GIVEN a blank correlation ID WHEN sanitized THEN null is returned")
  void blankCorrelationIdReturnsNull() {
    assertNull(IncomingLoggingFilter.sanitizeCorrelationId("   "));
    assertNull(IncomingLoggingFilter.sanitizeCorrelationId(null));
  }
}
