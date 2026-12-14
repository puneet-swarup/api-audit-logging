package com.api.audit.micronaut;

import static org.assertj.core.api.Assertions.assertThat;

import com.api.audit.model.AuditLogRecord;
import com.api.audit.model.AuditOutcome;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AuditRecordFactoryTest {

  private AuditLoggingConfiguration configuration;
  private AuditRecordFactory factory;

  @BeforeEach
  void setUp() {
    configuration = new AuditLoggingConfiguration();
    configuration.setServiceName("orders");
    factory = new AuditRecordFactory(configuration);
  }

  @Test
  @DisplayName("GIVEN an inbound request WHEN recorded THEN the method, path and status are captured")
  void recordsTheRequestFacts() {
    HttpRequest<?> request =
        HttpRequest.GET("/orders/42?expand=items")
            .header("X-Correlation-Id", "corr-1")
            .header("User-Agent", "JUnit");

    AuditLogRecord record = factory.inbound(request, HttpResponse.ok(), 12L, null);

    assertThat(record.getServiceName()).isEqualTo("orders");
    assertThat(record.getType()).isEqualTo("INCOMING");
    assertThat(record.getMethod()).isEqualTo("GET");
    assertThat(record.getUrl()).isEqualTo("/orders/42");
    assertThat(record.getQueryString()).isEqualTo("expand=items");
    assertThat(record.getHttpStatus()).isEqualTo(200);
    assertThat(record.getDuration()).isEqualTo(12L);
    assertThat(record.getCorrelationId()).isEqualTo("corr-1");
    assertThat(record.getUserAgent()).isEqualTo("JUnit");
    assertThat(record.getTags()).containsEntry("source", "micronaut-inbound");
  }

  @Test
  @DisplayName("GIVEN a successful request WHEN enriched THEN the outcome is SUCCESS")
  void enrichesTheOutcome() {
    AuditLogRecord record = factory.inbound(HttpRequest.GET("/orders"), HttpResponse.ok(), 5L, null);

    assertThat(record.getOutcome()).isEqualTo(AuditOutcome.SUCCESS);
    assertThat(record.getAction()).isEqualTo("GET");
    assertThat(record.getResource()).isEqualTo("/orders");
  }

  @Test
  @DisplayName("GIVEN a failing request WHEN recorded THEN the type and error are captured")
  void recordsFailures() {
    AuditLogRecord record =
        factory.inbound(
            HttpRequest.GET("/orders"), HttpResponse.serverError(), 8L, new IllegalStateException("boom"));

    assertThat(record.getType()).isEqualTo("INCOMING_ERROR");
    assertThat(record.getErrorType()).isEqualTo("java.lang.IllegalStateException");
    assertThat(record.getErrorMessage()).isEqualTo("boom");
    assertThat(record.getOutcome()).isEqualTo(AuditOutcome.FAILURE);
  }

  @Test
  @DisplayName("GIVEN a traceparent header WHEN recorded THEN the trace id is captured")
  void capturesTraceContext() {
    HttpRequest<?> request =
        HttpRequest.GET("/orders")
            .header("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");

    AuditLogRecord record = factory.inbound(request, HttpResponse.ok(), 1L, null);

    assertThat(record.getTraceId()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
  }

  @Test
  @DisplayName("GIVEN body capture on WHEN the body carries a PAN THEN the value is masked")
  void masksBodies() {
    configuration.setCaptureBodies(true);
    HttpRequest<String> request = HttpRequest.POST("/pay", "pan ABCDE1234F");

    AuditLogRecord record = factory.inbound(request, HttpResponse.ok(), 3L, null);

    assertThat(record.getRequestBody()).contains("[MASKED:PAN]").doesNotContain("ABCDE1234F");
  }

  @Test
  @DisplayName("GIVEN body capture off WHEN recorded THEN no body is stored")
  void bodiesAreOffByDefault() {
    HttpRequest<String> request = HttpRequest.POST("/pay", "pan ABCDE1234F");

    AuditLogRecord record = factory.inbound(request, HttpResponse.ok(), 3L, null);

    assertThat(record.getRequestBody()).isNull();
  }

  @Test
  @DisplayName("GIVEN a long body WHEN captured THEN it is truncated with a marker")
  void truncatesLongBodies() {
    configuration.setCaptureBodies(true);
    configuration.setMaxBodySize(10);
    HttpRequest<String> request = HttpRequest.POST("/pay", "0123456789ABCDEF");

    AuditLogRecord record = factory.inbound(request, HttpResponse.ok(), 3L, null);

    assertThat(record.getRequestBody()).contains("TRUNCATED");
  }

  @Test
  @DisplayName("GIVEN an outbound call WHEN recorded THEN the type and url are captured")
  void recordsOutboundCalls() {
    AuditLogRecord record =
        factory.outbound(HttpRequest.GET("https://inventory.example.com/stock"), HttpResponse.ok(), 20L, null);

    assertThat(record.getType()).isEqualTo("OUTGOING");
    assertThat(record.getUrl()).contains("inventory.example.com");
    assertThat(record.getTags()).containsEntry("source", "micronaut-outbound");
    assertThat(record.getOutcome()).isEqualTo(AuditOutcome.SUCCESS);
  }
}
