package com.api.audit.micronaut;

import com.api.audit.mask.SensitiveValueMasker;
import com.api.audit.model.AuditEnrichment;
import com.api.audit.model.AuditLogRecord;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpHeaders;
import jakarta.inject.Singleton;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.MDC;

/**
 * Builds an audit record from a Micronaut request and response.
 *
 * <p>Deliberately the same record shape as the Spring adapter — same fields, same enrichment, same masking —
 * because the point of the model split was that both adapters produce records a single SIEM mapping can read.
 *
 * <p>Masking is applied here rather than in the store, so a record is never held in memory in the clear for
 * longer than the request itself.
 *
 * @author Puneet Swarup
 */
@Singleton
public class AuditRecordFactory {

  private static final String CORRELATION_HEADER = "X-Correlation-Id";
  private static final String TRACEPARENT = "traceparent";

  private final AuditLoggingConfiguration configuration;
  private final SensitiveValueMasker valueMasker;

  /**
   * Creates the factory.
   *
   * @param configuration the adapter configuration
   */
  public AuditRecordFactory(AuditLoggingConfiguration configuration) {
    this.configuration = configuration;
    this.valueMasker = SensitiveValueMasker.all();
  }

  /**
   * Builds a record for an inbound request.
   *
   * @param request the request
   * @param response the response, or {@code null} when the handler threw
   * @param durationMillis how long the request took
   * @param failure the exception that ended the request, or {@code null}
   * @return the record
   */
  public AuditLogRecord inbound(
      HttpRequest<?> request, HttpResponse<?> response, long durationMillis, Throwable failure) {
    Map<String, String> tags = new LinkedHashMap<>();
    tags.put("source", "micronaut-inbound");

    String body = null;
    if (configuration.isCaptureBodies()) {
      body = valueMasker.mask(readBody(request));
    }

    AuditLogRecord record =
        AuditLogRecord.builder()
            .serviceName(configuration.getServiceName())
            .type(failure == null ? "INCOMING" : "INCOMING_ERROR")
            .method(request.getMethodName())
            .url(request.getPath())
            .queryString(request.getUri().getQuery())
            .requestHeaders(
                configuration.isCaptureHeaders() ? headers(request.getHeaders()) : null)
            .responseHeaders(
                configuration.isCaptureHeaders() && response != null
                    ? headers(response.getHeaders())
                    : null)
            .requestBody(body)
            .httpStatus(response == null ? null : response.getStatus().getCode())
            .duration(durationMillis)
            .correlationId(correlationId(request))
            .clientIp(clientIp(request))
            .userAgent(request.getHeaders().get("User-Agent"))
            .traceId(traceId(request))
            .spanId(spanId(request))
            .errorType(failure == null ? null : failure.getClass().getName())
            .errorMessage(failure == null ? null : failure.getMessage())
            .tags(tags)
            .timestamp(LocalDateTime.now())
            .build();

    return AuditEnrichment.enrich(record);
  }

  /**
   * Builds a record for an outbound client call.
   *
   * @param request the outbound request
   * @param response the response, or {@code null} when the call failed
   * @param durationMillis how long the call took
   * @param failure the exception, or {@code null}
   * @return the record
   */
  public AuditLogRecord outbound(
      HttpRequest<?> request, HttpResponse<?> response, long durationMillis, Throwable failure) {
    Map<String, String> tags = new LinkedHashMap<>();
    tags.put("source", "micronaut-outbound");

    AuditLogRecord record =
        AuditLogRecord.builder()
            .serviceName(configuration.getServiceName())
            .type(failure == null ? "OUTGOING" : "OUTGOING_ERROR")
            .method(request.getMethodName())
            .url(String.valueOf(request.getUri()))
            .queryString(request.getUri().getQuery())
            .httpStatus(response == null ? null : response.getStatus().getCode())
            .duration(durationMillis)
            .correlationId(correlationId(request))
            .traceId(traceId(request))
            .errorType(failure == null ? null : failure.getClass().getName())
            .errorMessage(failure == null ? null : failure.getMessage())
            .tags(tags)
            .timestamp(LocalDateTime.now())
            .build();

    return AuditEnrichment.enrich(record);
  }

  private String correlationId(HttpRequest<?> request) {
    String header = request.getHeaders().get(CORRELATION_HEADER);
    if (header != null && !header.isBlank()) {
      return header;
    }
    String fromMdc = MDC.get("correlationId");
    return fromMdc != null && !fromMdc.isBlank() ? fromMdc : null;
  }

  private String traceId(HttpRequest<?> request) {
    String fromMdc = MDC.get("traceId");
    if (fromMdc != null && !fromMdc.isBlank()) {
      return fromMdc;
    }
    String[] parts = com.api.audit.util.TraceIds.parse(request.getHeaders().get(TRACEPARENT));
    return parts == null ? null : parts[0];
  }

  private String spanId(HttpRequest<?> request) {
    String fromMdc = MDC.get("spanId");
    if (fromMdc != null && !fromMdc.isBlank()) {
      return fromMdc;
    }
    return null;
  }

  private String clientIp(HttpRequest<?> request) {
    String forwarded = request.getHeaders().get("X-Forwarded-For");
    if (forwarded != null && !forwarded.isBlank()) {
      return forwarded.split(",")[0].trim();
    }
    return request.getRemoteAddress() == null
        ? null
        : request.getRemoteAddress().getAddress().getHostAddress();
  }

  private String readBody(HttpRequest<?> request) {
    return request
        .getBody(String.class)
        .map(this::truncate)
        .orElse(null);
  }

  private String truncate(String body) {
    if (body == null) {
      return null;
    }
    int limit = configuration.getMaxBodySize();
    if (limit <= 0 || body.length() <= limit) {
      return body;
    }
    return body.substring(0, limit)
        + "[TRUNCATED: body was longer than "
        + limit
        + " characters]";
  }

  private String headers(HttpHeaders headers) {
    return headers
        .asMap()
        .entrySet()
        .stream()
        .map(entry -> entry.getKey() + "=" + String.join(",", entry.getValue()))
        .collect(Collectors.joining("; "));
  }
}
