package com.api.audit.event;

import com.api.audit.model.AuditLogRecord;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * Wraps an audit record in a CloudEvents 1.0 JSON envelope.
 *
 * <p><b>Why:</b> a sink should not need a bespoke mapping per producer. CloudEvents is the interchange
 * format event routers, Kafka bridges and serverless platforms already understand, so an audit record
 * wrapped in it can be routed, filtered and delivered without code.
 *
 * <p>The envelope carries the record verbatim under {@code data}; nothing is renamed or dropped, so a
 * consumer that already reads the flat JSON keeps working.
 *
 * @author Puneet Swarup
 */
public final class CloudEventEnvelope {

  /** CloudEvents specification version this envelope implements. */
  public static final String SPEC_VERSION = "1.0";

  /** Prefix for the CloudEvents {@code type} attribute. */
  public static final String TYPE_PREFIX = "io.github.puneet-swarup.audit.";

  private static final DateTimeFormatter TIME_FORMAT =
      DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

  private static final ObjectMapper MAPPER =
      new ObjectMapper()
          .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
          .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

  private CloudEventEnvelope() {}

  /**
   * Builds the envelope for a record.
   *
   * @param record the record to wrap
   * @return the envelope as a JSON object node
   */
  public static ObjectNode of(AuditLogRecord record) {
    ObjectNode envelope = MAPPER.createObjectNode();
    envelope.put("specversion", SPEC_VERSION);
    envelope.put("id", UUID.randomUUID().toString());
    envelope.put("source", sourceOf(record));
    envelope.put("type", TYPE_PREFIX + typeOf(record));
    if (record.getTimestamp() != null) {
      envelope.put("time", TIME_FORMAT.format(record.getTimestamp().toInstant(ZoneOffset.UTC)));
    }
    envelope.put("datacontenttype", "application/json");
    if (record.getCorrelationId() != null) {
      envelope.put("subject", record.getCorrelationId());
    }
    if (record.getTraceId() != null) {
      ObjectNode extensions = envelope.putObject("traceparent");
      extensions.put("traceid", record.getTraceId());
      if (record.getSpanId() != null) {
        extensions.put("spanid", record.getSpanId());
      }
    }
    envelope.set("data", MAPPER.valueToTree(record));
    return envelope;
  }

  /**
   * Serializes the envelope for a record.
   *
   * @param record the record to wrap
   * @return the envelope as JSON
   * @throws JsonProcessingException if the record cannot be serialized
   */
  public static String toJson(AuditLogRecord record) throws JsonProcessingException {
    return MAPPER.writeValueAsString(of(record));
  }

  private static String sourceOf(AuditLogRecord record) {
    String service = record.getServiceName();
    return service == null || service.isBlank() ? "urn:audit:unknown-service" : "urn:audit:" + service;
  }

  private static String typeOf(AuditLogRecord record) {
    String type = record.getType();
    return type == null || type.isBlank() ? "unknown" : type.toLowerCase(java.util.Locale.ROOT);
  }
}
