package com.api.audit.util;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;
import org.slf4j.MDC;

/**
 * Resolves the distributed-tracing identifiers for an audit record.
 *
 * <p><b>Why this exists:</b> an audit row that cannot be tied to a trace is a dead end during an
 * incident. The record carries the trace and span identifiers so a search can pull every audited
 * action from one request, and so an APM trace can be joined to the audit trail.
 *
 * <p><b>Two sources, in order.</b> First the MDC, which is where Micrometer Tracing and most tracing
 * bridges put {@code traceId} and {@code spanId} for the current thread — that is the most accurate
 * value, because it is the span actually executing. If the MDC is empty, the W3C {@code traceparent}
 * request header is parsed, which covers services that propagate context without instrumenting the
 * audit library's thread.
 *
 * <p>Values are validated before use: a malformed or all-zero identifier is rejected rather than
 * written into a record, because a wrong trace id is worse than none.
 *
 * @author Puneet Swarup
 */
public final class TraceContext {

  /** MDC key Micrometer Tracing uses for the trace id. */
  public static final String MDC_TRACE_ID = "traceId";

  /** MDC key Micrometer Tracing uses for the span id. */
  public static final String MDC_SPAN_ID = "spanId";

  /** The W3C trace-context header. */
  public static final String TRACEPARENT_HEADER = "traceparent";

  private TraceContext() {}

  /**
   * Resolves the trace id for a request.
   *
   * @param request the inbound request; may be {@code null}
   * @return a 32-character lowercase hex trace id, or {@code null} when none can be trusted
   */
  public static String traceId(HttpServletRequest request) {
    String fromMdc = validTraceId(MDC.get(MDC_TRACE_ID));
    if (fromMdc != null) {
      return fromMdc;
    }
    String[] parts = parseTraceparent(request);
    return parts == null ? null : parts[0];
  }

  /**
   * Resolves the span id for a request.
   *
   * @param request the inbound request; may be {@code null}
   * @return a 16-character lowercase hex span id, or {@code null} when none can be trusted
   */
  public static String spanId(HttpServletRequest request) {
    String fromMdc = validSpanId(MDC.get(MDC_SPAN_ID));
    if (fromMdc != null) {
      return fromMdc;
    }
    String[] parts = parseTraceparent(request);
    return parts == null ? null : parts[1];
  }

  /**
   * Parses a W3C {@code traceparent} header.
   *
   * <p>Format: {@code version-traceid-parentid-flags}, for example {@code
   * 00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01}. Only version {@code 00} is defined;
   * unknown versions are still parsed because the specification requires forward compatibility for
   * the first four fields.
   *
   * @param header the header value; may be {@code null} or malformed
   * @return {@code [traceId, spanId]}, or {@code null} when the header is absent or invalid
   */
  public static String[] parseTraceparent(String header) {
    if (header == null) {
      return null;
    }
    String[] fields = header.trim().split("-");
    if (fields.length < 4) {
      return null;
    }
    String traceId = validTraceId(fields[1]);
    String spanId = validSpanId(fields[2]);
    if (traceId == null || spanId == null) {
      return null;
    }
    return new String[] {traceId, spanId};
  }

  private static String[] parseTraceparent(HttpServletRequest request) {
    if (request == null) {
      return null;
    }
    try {
      return parseTraceparent(request.getHeader(TRACEPARENT_HEADER));
    } catch (RuntimeException ex) {
      return null;
    }
  }

  /**
   * Validates a trace id.
   *
   * @param candidate the value to check
   * @return the lowercase id, or {@code null} when it is not 32 hex characters or is all zeros
   */
  public static String validTraceId(String candidate) {
    return validHex(candidate, 32);
  }

  /**
   * Validates a span id.
   *
   * @param candidate the value to check
   * @return the lowercase id, or {@code null} when it is not 16 hex characters or is all zeros
   */
  public static String validSpanId(String candidate) {
    return validHex(candidate, 16);
  }

  private static String validHex(String candidate, int length) {
    if (candidate == null || candidate.length() != length) {
      return null;
    }
    String lower = candidate.toLowerCase(Locale.ROOT);
    boolean allZero = true;
    for (int i = 0; i < lower.length(); i++) {
      char c = lower.charAt(i);
      boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
      if (!hex) {
        return null;
      }
      if (c != '0') {
        allZero = false;
      }
    }
    return allZero ? null : lower;
  }
}
