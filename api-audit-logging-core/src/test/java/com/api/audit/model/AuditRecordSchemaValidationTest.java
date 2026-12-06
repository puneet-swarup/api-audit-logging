package com.api.audit.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Validates records the library actually writes against the schema it publishes.
 *
 * <p>The earlier field-name comparison proved the two agree on names; this proves a consumer following
 * the README can validate the output. The record is serialized with the same mapper the CloudEvents
 * envelope uses, so nulls are written exactly as they are in production.
 *
 * @author Puneet Swarup
 */
class AuditRecordSchemaValidationTest {

  private static final ObjectMapper MAPPER =
      new ObjectMapper()
          .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
          .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

  private static JsonSchema schema;

  @BeforeAll
  static void loadSchema() throws Exception {
    try (InputStream in =
        AuditRecordSchemaValidationTest.class.getResourceAsStream(
            "/schema/audit-log-record-v3.schema.json")) {
      assertThat(in).isNotNull();
      schema =
          JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
              .getSchema(in);
    }
  }

  private Set<ValidationMessage> validate(AuditLogRecord record) throws Exception {
    JsonNode node = MAPPER.valueToTree(record);
    return schema.validate(node);
  }

  @Test
  @DisplayName("GIVEN a minimal record WHEN validated THEN it passes the published schema")
  void minimalRecordValidates() throws Exception {
    AuditLogRecord record =
        AuditLogRecord.builder()
            .serviceName("orders")
            .type("INCOMING")
            .timestamp(LocalDateTime.now())
            .build();

    assertThat(validate(record)).isEmpty();
  }

  @Test
  @DisplayName("GIVEN a fully populated record WHEN validated THEN it passes the published schema")
  void fullRecordValidates() throws Exception {
    AuditLogRecord record =
        AuditLogRecord.builder()
            .serviceName("orders")
            .type("INCOMING")
            .actor("alice")
            .action("GET")
            .resource("/orders/42")
            .outcome(AuditOutcome.SUCCESS)
            .method("GET")
            .description("GET_ORDERS")
            .url("/orders/42")
            .queryString("page=2")
            .requestHeaders("{\"a\":[\"b\"]}")
            .responseHeaders("{\"c\":[\"d\"]}")
            .requestBody("{}")
            .responseBody("{}")
            .httpStatus(200)
            .duration(12L)
            .correlationId("corr-1")
            .traceId("4bf92f3577b34da6a3ce929d0e0e4736")
            .spanId("00f067aa0ba902b7")
            .parentSpanId("1111111122222222")
            .clientIp("203.0.113.1")
            .userAgent("JUnit")
            .principalName("alice")
            .errorType("None")
            .errorMessage("")
            .tags(Map.of("env", "test"))
            .timestamp(LocalDateTime.now())
            .build();

    assertThat(validate(record)).isEmpty();
  }

  @Test
  @DisplayName("GIVEN a record with no outcome WHEN validated THEN null is accepted")
  void nullOutcomeIsAccepted() throws Exception {
    AuditLogRecord record =
        AuditLogRecord.builder()
            .serviceName("orders")
            .type("OUTGOING")
            .outcome(null)
            .timestamp(LocalDateTime.now())
            .build();

    assertThat(validate(record)).isEmpty();
  }

  @Test
  @DisplayName("GIVEN a malformed trace id WHEN validated THEN the schema rejects it")
  void malformedTraceIdIsRejected() throws Exception {
    AuditLogRecord record =
        AuditLogRecord.builder()
            .serviceName("orders")
            .type("INCOMING")
            .traceId("not-a-trace-id")
            .timestamp(LocalDateTime.now())
            .build();

    assertThat(validate(record)).isNotEmpty();
  }

  @Test
  @DisplayName("GIVEN a record missing its service name WHEN validated THEN the schema rejects it")
  void missingRequiredFieldIsRejected() throws Exception {
    AuditLogRecord record =
        AuditLogRecord.builder().type("INCOMING").timestamp(LocalDateTime.now()).build();

    assertThat(validate(record)).isNotEmpty();
  }
}
