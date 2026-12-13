package com.api.audit.event;

import static org.assertj.core.api.Assertions.assertThat;

import com.api.audit.model.AuditLogRecord;
import com.api.audit.model.AuditOutcome;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CloudEventEnvelopeTest {

  private final ObjectMapper mapper =
      new ObjectMapper()
          .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
          .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

  private AuditLogRecord record() {
    return AuditLogRecord.builder()
        .serviceName("orders")
        .type("auth.login.success")
        .actor("alice")
        .action("POST")
        .resource("/login")
        .outcome(AuditOutcome.SUCCESS)
        .correlationId("corr-1")
        .traceId("4bf92f3577b34da6a3ce929d0e0e4736")
        .spanId("00f067aa0ba902b7")
        .httpStatus(200)
        .timestamp(LocalDateTime.of(2026, 12, 6, 10, 30, 15))
        .build();
  }

  @Test
  @DisplayName("GIVEN a record WHEN wrapped THEN the CloudEvents attributes are present")
  void envelopeHasTheRequiredAttributes() {
    JsonNode envelope = CloudEventEnvelope.of(record());

    assertThat(envelope.get("specversion").asText()).isEqualTo("1.0");
    assertThat(envelope.get("id").asText()).isNotBlank();
    assertThat(envelope.get("source").asText()).isEqualTo("urn:audit:orders");
    assertThat(envelope.get("type").asText())
        .isEqualTo("io.github.puneet-swarup.audit.auth.login.success");
    assertThat(envelope.get("time").asText()).startsWith("2026-12-06T10:30:15");
    assertThat(envelope.get("datacontenttype").asText()).isEqualTo("application/json");
    assertThat(envelope.get("subject").asText()).isEqualTo("corr-1");
  }

  @Test
  @DisplayName("GIVEN a record WHEN wrapped THEN the record is carried unchanged under data")
  void dataIsTheRecord() {
    JsonNode data = CloudEventEnvelope.of(record()).get("data");

    assertThat(data.get("actor").asText()).isEqualTo("alice");
    assertThat(data.get("outcome").asText()).isEqualTo("SUCCESS");
    assertThat(data.get("schemaVersion").asInt()).isEqualTo(4);
    assertThat(data.get("httpStatus").asInt()).isEqualTo(200);
  }

  @Test
  @DisplayName("GIVEN trace identifiers WHEN wrapped THEN traceparent is a string extension")
  void traceContextIsAStringExtension() {
    JsonNode envelope = CloudEventEnvelope.of(record());

    // CloudEvents extension values are scalars; an object would be rejected by a compliant router.
    assertThat(envelope.get("traceparent").isTextual()).isTrue();
    assertThat(envelope.get("traceparent").asText())
        .isEqualTo("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
  }

  @Test
  @DisplayName("GIVEN the same record twice WHEN wrapped THEN the event id is stable")
  void eventIdIsDeterministic() {
    assertThat(CloudEventEnvelope.of(record()).get("id").asText())
        .isEqualTo(CloudEventEnvelope.of(record()).get("id").asText());
  }

  @Test
  @DisplayName("GIVEN a record without a service name WHEN wrapped THEN the source falls back")
  void missingServiceNameFallsBack() {
    AuditLogRecord bare =
        AuditLogRecord.builder().type("INCOMING").timestamp(LocalDateTime.now()).build();

    assertThat(CloudEventEnvelope.of(bare).get("source").asText())
        .isEqualTo("urn:audit:unknown-service");
  }

  @Test
  @DisplayName("GIVEN a record WHEN serialized THEN the output parses as JSON")
  void serializes() throws Exception {
    String json = CloudEventEnvelope.toJson(record());

    assertThat(mapper.readTree(json).get("specversion").asText()).isEqualTo("1.0");
  }
}
