package com.api.audit.event;

import com.api.audit.model.AuditLogRecord;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.ZoneOffset;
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
    // Deterministic: the same record re-emitted (retry, replay) keeps one event id, so a router that
    // deduplicates on id can actually do so.
    envelope.put("id", eventId(record));
    envelope.put("source", sourceOf(record));
    envelope.put("type", TYPE_PREFIX + typeOf(record));
    if (record.getTimestamp() != null) {
      // Full precision: truncating to milliseconds would make the envelope time disagree with the
      // record timestamp it is supposed to represent.
      envelope.put("time", java.time.format.DateTimeFormatter.ISO_INSTANT.format(
          record.getTimestamp().toInstant(ZoneOffset.UTC)));
    }
    envelope.put("datacontenttype", "application/json");
    if (record.getCorrelationId() != null && !record.getCorrelationId().isBlank()) {
      envelope.put("subject", record.getCorrelationId());
    }
    if (record.getTraceId() != null) {
      // A string, not an object: CloudEvents extension attribute values are scalars, so an object
      // here is rejected or stripped by spec-compliant routers.
      envelope.put("traceparent", traceparent(record));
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

  /**
   * Builds the W3C trace-context header value for the record.
   *
   * @param record the record
   * @return the traceparent value, or the bare trace id when no span is known
   */
  private static String traceparent(AuditLogRecord record) {
    if (record.getSpanId() == null) {
      return record.getTraceId();
    }
    return "00-" + record.getTraceId() + "-" + record.getSpanId() + "-01";
  }

  /**
   * Derives a stable event id from the facts that identify the event.
   *
   * @param record the record
   * @return a name-based UUID
   */
  private static String eventId(AuditLogRecord record) {
    String identity =
        record.getServiceName()
            + "|"
            + record.getType()
            + "|"
            + record.getTimestamp()
            + "|"
            + record.getCorrelationId()
            + "|"
            + record.getUrl();
    return UUID.nameUUIDFromBytes(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8))
        .toString();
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
