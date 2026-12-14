package com.api.audit.util;

import java.util.Locale;

/**
 * Parses and validates W3C trace-context identifiers.
 *
 * <p>Framework-neutral on purpose: both the Spring and the Micronaut adapter must accept exactly the same
 * headers and reject exactly the same malformed values, so the parsing lives in one place rather than being
 * reimplemented per adapter.
 *
 * @author Puneet Swarup
 */
public final class TraceIds {

  /** The W3C trace-context header. */
  public static final String TRACEPARENT_HEADER = "traceparent";

  private TraceIds() {}

  /**
   * Parses a {@code traceparent} header.
   *
   * <p>Format: {@code version-traceid-parentid-flags}. The version must be two lowercase hex characters and
   * not {@code ff}; the flags must be two hex characters. Fields beyond the fourth are ignored, as the
   * specification requires for forward compatibility.
   *
   * @param header the header value; may be {@code null} or malformed
   * @return {@code [traceId, parentSpanId]}, or {@code null} when the header is absent or invalid
   */
  public static String[] parse(String header) {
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
