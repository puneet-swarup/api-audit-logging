package com.api.audit.util;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;
import org.slf4j.MDC;

/**
 * Resolves the distributed-tracing identifiers for an audit record.
 *
 * <p><b>Why this exists:</b> an audit row that cannot be tied to a trace is a dead end during an
 * incident. The record carries the trace, the local span and the caller's span so a search can pull
 * every audited action from one request and an APM trace can be joined to the audit trail.
 *
 * <p><b>Three identifiers, two sources, one decision.</b> The identifiers are resolved <em>as a
 * set</em>, never one by one: mixing a trace id from one source with a span id from another would
 * produce a pair that belongs to two different traces, which is worse than recording nothing.
 *
 * <ul>
 *   <li>the MDC, where Micrometer Tracing and most bridges put {@code traceId} and {@code spanId} for
 *       the current thread — this is the span that actually executed
 *   <li>the W3C {@code traceparent} request header, whose span id is the <em>caller's</em> span, not
 *       ours
 * </ul>
 *
 * <p>So {@code spanId} is only ever filled from the MDC, and {@code parentSpanId} only from the
 * header — and only when the header's trace id matches the trace id actually recorded.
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

  /** Request attribute the filter uses to pin the resolved ids for the life of the request. */
  public static final String REQUEST_ATTRIBUTE = "AUDIT_LOG_TRACE_CONTEXT";

  private TraceContext() {}

  /**
   * The resolved identifiers for one request. Any field may be {@code null} when it could not be
   * established with confidence.
   *
   * @param traceId the trace this request belongs to
   * @param spanId the span that served the request, when the host is instrumented
   * @param parentSpanId the caller's span, when it was propagated in the header
   */
  public record TraceIds(String traceId, String spanId, String parentSpanId) {}

  /** No identifiers available. */
  private static final TraceIds EMPTY = new TraceIds(null, null, null);

  /**
   * Resolves all three identifiers from the MDC and the request header.
   *
   * @param request the inbound request; may be {@code null}
   * @return the resolved set, never {@code null}
   */
  public static TraceIds resolve(HttpServletRequest request) {
    String[] fromHeader = parseHeader(request);
    String headerTrace = fromHeader == null ? null : fromHeader[0];
    String headerSpan = fromHeader == null ? null : fromHeader[1];

    String mdcTrace = validTraceId(MDC.get(MDC_TRACE_ID));
    if (mdcTrace != null) {
      // The local span is known only from the MDC. The header's span id is the caller's, and is only
      // trustworthy as a parent when both sources agree on the trace.
      String mdcSpan = validSpanId(MDC.get(MDC_SPAN_ID));
      String parent = mdcTrace.equals(headerTrace) ? headerSpan : null;
      return new TraceIds(mdcTrace, mdcSpan, parent);
    }
    if (headerTrace != null) {
      // Nothing local is known, so there is no span id of our own to claim.
      return new TraceIds(headerTrace, null, headerSpan);
    }
    return EMPTY;
  }

  /**
   * Resolves the identifiers once per request and pins them to it, so a later filter cannot clear
   * the MDC out from under the audit record.
   *
   * @param request the inbound request; may be {@code null}
   * @return the resolved set, never {@code null}
   */
  public static TraceIds resolveAndPin(HttpServletRequest request) {
    if (request == null) {
      return resolve(null);
    }
    Object pinned = request.getAttribute(REQUEST_ATTRIBUTE);
    if (pinned instanceof TraceIds ids) {
      return ids;
    }
    TraceIds ids = resolve(request);
    request.setAttribute(REQUEST_ATTRIBUTE, ids);
    return ids;
  }

  /**
   * Parses a W3C {@code traceparent} header.
   *
   * <p>Format: {@code version-traceid-parentid-flags}, for example {@code
   * 00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01}. The version must be two lowercase hex
   * characters and not {@code ff}; the flags must be two hex characters. Fields beyond the fourth
   * are ignored, as the specification requires for forward compatibility.
   *
   * @param header the header value; may be {@code null} or malformed
   * @return {@code [traceId, parentSpanId]}, or {@code null} when the header is absent or invalid
   */
  public static String[] parseTraceparent(String header) {
    if (header == null) {
      return null;
    }
    String[] fields = header.trim().split("-");
    if (fields.length < 4) {
      return null;
    }
    String version = fields[0];
    if (version.length() != 2 || !isHex(version) || "ff".equals(version)) {
      return null;
    }
    if (fields[3].length() != 2 || !isHex(fields[3])) {
      return null;
    }
    String traceId = validTraceId(fields[1]);
    String spanId = validSpanId(fields[2]);
    if (traceId == null || spanId == null) {
      return null;
    }
    return new String[] {traceId, spanId};
  }

  private static String[] parseHeader(HttpServletRequest request) {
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
    if (candidate == null || candidate.length() != length || !isHex(candidate)) {
      return null;
    }
    String lower = candidate.toLowerCase(Locale.ROOT);
    return "0".repeat(length).equals(lower) ? null : lower;
  }

  private static boolean isHex(String value) {
    for (int i = 0; i < value.length(); i++) {
      char c = Character.toLowerCase(value.charAt(i));
      if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
        return false;
      }
    }
    return true;
  }
}
