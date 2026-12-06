package com.api.audit.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Pins the published JSON Schema to the record the library actually writes.
 *
 * <p>The schema ships as a resource so consumers can validate against it. A schema that drifts from
 * the code is worse than none, so this test asserts the field sets agree in both directions.
 *
 * @author Puneet Swarup
 */
class AuditRecordSchemaTest {

  private final ObjectMapper mapper =
      new ObjectMapper()
          .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
          .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

  private JsonNode schema() throws Exception {
    try (InputStream in =
        getClass().getResourceAsStream("/schema/audit-log-record-v4.schema.json")) {
      assertThat(in).as("schema resource must ship on the classpath").isNotNull();
      return mapper.readTree(in);
    }
  }

  @Test
  @DisplayName("GIVEN the shipped schema WHEN read THEN it is draft 2020-12 and versioned to 4")
  void schemaDeclaresItsVersion() throws Exception {
    JsonNode schema = schema();

    assertThat(schema.get("$schema").asText()).contains("2020-12");
    assertThat(schema.get("properties").get("schemaVersion").get("const").asInt())
        .isEqualTo(AuditLogRecord.CURRENT_SCHEMA_VERSION);
  }

  @Test
  @DisplayName("GIVEN a fully populated record WHEN compared to the schema THEN every field is described")
  void everyRecordFieldIsInTheSchema() throws Exception {
    JsonNode properties = schema().get("properties");
    AuditLogRecord record =
        AuditLogRecord.builder()
            .serviceName("orders")
            .type("INCOMING")
            .actor("alice")
            .action("GET")
            .resource("/orders")
            .outcome(AuditOutcome.SUCCESS)
            .recordHash("a".repeat(64))
            .previousHash("b".repeat(64))
            .method("GET")
            .description("GET_ORDERS")
            .url("/orders")
            .queryString("a=1")
            .requestHeaders("{}")
            .responseHeaders("{}")
            .requestBody("{}")
            .responseBody("{}")
            .httpStatus(200)
            .duration(5L)
            .correlationId("corr")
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

    JsonNode serialized = mapper.valueToTree(record);
    serialized
        .fieldNames()
        .forEachRemaining(
            field ->
                assertThat(properties.has(field))
                    .as("schema must describe the record field %s", field)
                    .isTrue());

    properties
        .fieldNames()
        .forEachRemaining(
            field ->
                assertThat(serialized.has(field))
                    .as("schema declares %s but the record does not write it", field)
                    .isTrue());
  }

  @Test
  @DisplayName("GIVEN a record WHEN serialized THEN trace ids match the schema pattern")
  void traceIdPatternMatches() throws Exception {
    String pattern = schema().get("properties").get("traceId").get("pattern").asText();
    AuditLogRecord record =
        AuditLogRecord.builder()
            .serviceName("orders")
            .type("INCOMING")
            .traceId("4bf92f3577b34da6a3ce929d0e0e4736")
            .timestamp(LocalDateTime.now())
            .build();

    assertThat(mapper.valueToTree(record).get("traceId").asText()).matches(pattern);
  }

  @Test
  @DisplayName("GIVEN the outcome enum WHEN compared to the schema THEN both list the same values")
  void outcomeEnumMatches() throws Exception {
    JsonNode values = schema().get("properties").get("outcome").get("enum");

    for (AuditOutcome outcome : AuditOutcome.values()) {
      assertThat(values.toString()).contains(outcome.name());
    }
    // The enum also allows null, because the record writes an unknown outcome as null.
    assertThat(values.size()).isEqualTo(AuditOutcome.values().length + 1);
  }
}
