package com.api.audit.filter;

import com.api.audit.config.AuditLoggingProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Security filter that protects the {@code /internal/audit-logs} management endpoint.
 *
 * <p>Every request to {@code /internal/audit-logs} must include a shared API key in the {@value
 * #API_KEY_HEADER} request header. The expected key is configured via {@code
 * audit.logging.internal.api-key}.
 *
 * <p><b>Fail-secure behaviour:</b> If no key is configured (the property is blank or absent), the
 * endpoint is blocked entirely with {@code 403 Forbidden}. This prevents the endpoint from being
 * accidentally open in environments where the property was forgotten.
 *
 * <p>All other request paths pass through this filter without any checks.
 *
 * @author Puneet Swarup
 */
@Slf4j
public class AuditLogSecurityFilter extends OncePerRequestFilter {

  /** The HTTP request header that must carry the configured API key. */
  public static final String API_KEY_HEADER = "X-Audit-Api-Key";

  private static final String PROTECTED_PATH = "/internal/audit-logs";

  /** Request attribute carrying the resolved client address for the access record. */
  public static final String CLIENT_ADDRESS_ATTRIBUTE = "AUDIT_LOG_INTERNAL_CLIENT_ADDRESS";

  /** Request attribute carrying the name of the key that authorised the request. */
  public static final String CALLER_IDENTITY_ATTRIBUTE = "AUDIT_LOG_INTERNAL_CALLER";

  private final AuditLoggingProperties properties;

  /** Rate limiter for authenticated callers; {@code null} when rate limiting is disabled. */
  private final InternalEndpointRateLimiter rateLimiter;

  /**
   * Creates the filter without rate limiting.
   *
   * @param properties the library configuration
   */
  public AuditLogSecurityFilter(AuditLoggingProperties properties) {
    this(properties, null);
  }

  /**
   * Creates the filter.
   *
   * @param properties the library configuration
   * @param rateLimiter the rate limiter, or {@code null} to disable limiting
   */
  public AuditLogSecurityFilter(
      AuditLoggingProperties properties, InternalEndpointRateLimiter rateLimiter) {
    this.properties = properties;
    this.rateLimiter = rateLimiter;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {

    // Only apply the security check to the internal audit endpoint. The match must be exact or a
    // child path (e.g. /internal/audit-logs/42), never a prefix, so a lookalike path such as
    // /internal/audit-logs-evil is not accidentally treated as protected.
    if (!isProtectedPath(pathWithinApplication(request))) {
      chain.doFilter(request, response);
      return;
    }

    java.util.List<AuditLoggingProperties.Internal.NamedKey> namedKeys =
        properties.getInternal().getKeys();
    boolean hasNamedKeys = namedKeys != null && !namedKeys.isEmpty();
    String configuredKey = properties.getInternal().getApiKey();

    // Fail-secure: if no key is configured at all, block the endpoint entirely
    if (!hasNamedKeys && !StringUtils.hasText(configuredKey)) {
      log.warn(
          "[AuditLog] Request to {} blocked — audit.logging.internal.api-key is not configured.",
          PROTECTED_PATH);
      sendError(response, HttpStatus.FORBIDDEN, "Audit endpoint is not configured");
      return;
    }

    String providedKey = request.getHeader(API_KEY_HEADER);
    String identity = hasNamedKeys ? matchNamedKey(namedKeys, providedKey) : null;
    if (!hasNamedKeys && !constantTimeEquals(configuredKey, providedKey)) {
      identity = null;
    } else if (!hasNamedKeys) {
      identity = "api-key";
    }

    if (identity == null) {
      log.warn(
          "[AuditLog] Unauthorised request to {} — invalid or missing {} header.",
          PROTECTED_PATH,
          API_KEY_HEADER);
      sendError(response, HttpStatus.UNAUTHORIZED, "Invalid or missing API key");
      return;
    }
    request.setAttribute(CALLER_IDENTITY_ATTRIBUTE, identity);

    // Rate limiting applies only to authenticated callers: an unauthorised flood is answered with a
    // 401 and never reaches this branch, so it cannot consume another caller's budget. The identity
    // is the client address alone — the API key is a single deployment-wide secret, so it would add
    // no isolation, and any digest of it would be a crackable fingerprint in the logs.
    String caller = rateLimiter == null ? null : clientAddress(request);
    if (rateLimiter != null && !rateLimiter.tryAcquire(caller, System.currentTimeMillis())) {
      long retryAfter = rateLimiter.retryAfterSeconds(caller, System.currentTimeMillis());
      log.warn(
          "[AuditLog] Rate limit exceeded on {} for caller {} — retry after {}s.",
          PROTECTED_PATH,
          caller,
          retryAfter);
      response.setHeader("Retry-After", String.valueOf(retryAfter));
      sendError(response, HttpStatus.TOO_MANY_REQUESTS, "Rate limit exceeded");
      return;
    }
    request.setAttribute(CLIENT_ADDRESS_ATTRIBUTE, caller);

    chain.doFilter(request, response);
  }

  /**
   * Matches a presented key against the named keys.
   *
   * <p>Every configured key is compared in constant time, and the loop does not stop at the first match, so
   * timing does not reveal which key was presented or how many exist.
   *
   * @param namedKeys the configured keys
   * @param providedKey the presented key
   * @return the key's name, or {@code null} when no key matched
   */
  private String matchNamedKey(
      java.util.List<AuditLoggingProperties.Internal.NamedKey> namedKeys, String providedKey) {
    String matched = null;
    if (providedKey == null) {
      return null;
    }
    for (AuditLoggingProperties.Internal.NamedKey named : namedKeys) {
      if (named != null
          && StringUtils.hasText(named.getKey())
          && constantTimeEquals(named.getKey(), providedKey)) {
        matched = StringUtils.hasText(named.getId()) ? named.getId() : "unnamed";
      }
    }
    return matched;
  }

  /**
   * Resolves the client address used for rate limiting and for the access record.
   *
   * <p>The socket peer is used unless it is a configured trusted proxy, in which case the right-most
   * untrusted entry of {@code X-Forwarded-For} is used. A forwarded header from an untrusted peer is
   * ignored, so a caller cannot pick its own identity and escape the limit.
   *
   * @param request the current request
   * @return the client address, never {@code null}
   */
  String clientAddress(HttpServletRequest request) {
    String peer = request.getRemoteAddr();
    if (peer == null) {
      return "unknown";
    }
    java.util.List<String> trusted = properties.getInternal().getTrustedProxies();
    if (trusted == null || trusted.isEmpty() || !isTrustedProxy(peer, trusted)) {
      return peer;
    }
    String forwarded = request.getHeader("X-Forwarded-For");
    if (forwarded == null || forwarded.isBlank()) {
      return peer;
    }
    String[] hops = forwarded.split(",");
    for (int i = hops.length - 1; i >= 0; i--) {
      String hop = hops[i].trim();
      if (!hop.isEmpty() && !isTrustedProxy(hop, trusted)) {
        return hop;
      }
    }
    return hops[0].trim();
  }

  private boolean isTrustedProxy(String address, java.util.List<String> trusted) {
    for (String entry : trusted) {
      String candidate = entry == null ? "" : entry.trim();
      if (candidate.isEmpty()) {
        continue;
      }
      if (candidate.equals(address)) {
        return true;
      }
      int slash = candidate.indexOf('/');
      if (slash > 0 && inCidr(address, candidate)) {
        return true;
      }
    }
    return false;
  }

  /** Minimal CIDR check for IPv4; IPv6 entries must be listed individually. */
  private boolean inCidr(String address, String cidr) {
    try {
      String network = cidr.substring(0, cidr.indexOf('/'));
      int bits = Integer.parseInt(cidr.substring(cidr.indexOf('/') + 1));
      byte[] addressBytes = java.net.InetAddress.getByName(address).getAddress();
      byte[] networkBytes = java.net.InetAddress.getByName(network).getAddress();
      if (addressBytes.length != 4 || networkBytes.length != 4 || bits < 0 || bits > 32) {
        return false;
      }
      int mask = bits == 0 ? 0 : -1 << (32 - bits);
      int a = java.nio.ByteBuffer.wrap(addressBytes).getInt();
      int n = java.nio.ByteBuffer.wrap(networkBytes).getInt();
      return (a & mask) == (n & mask);
    } catch (RuntimeException | java.net.UnknownHostException ex) {
      return false;
    }
  }

  /**
   * Returns the request path with the servlet context path removed.
   *
   * <p>{@link HttpServletRequest#getRequestURI()} includes the context path, so an application
   * deployed under one (for example a WAR at {@code /orders}) reports {@code
   * /orders/internal/audit-logs}. Without stripping the context path the protected path would not
   * match and the endpoint would be served without any key check.
   *
   * @param request the current request
   * @return the path relative to the application, never {@code null}
   */
  static String pathWithinApplication(HttpServletRequest request) {
    String uri = request.getRequestURI();
    if (uri == null) {
      return "";
    }
    String contextPath = request.getContextPath();
    if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
      uri = uri.substring(contextPath.length());
    }
    String normalized = normalizePath(uri);
    return normalized.isEmpty() ? "/" : normalized;
  }

  /**
   * Normalizes a request path before the protected-path check.
   *
   * <p>Servlet containers accept path parameters ({@code /internal/audit-logs;jsessionid=x}) and
   * duplicate slashes ({@code //internal/audit-logs}), both of which reach the servlet for the same
   * endpoint. Comparing the raw URI let either form slip past the key check and be served
   * unauthenticated, so the path is stripped of path parameters, duplicate slashes and a trailing
   * slash before it is compared.
   *
   * @param path the raw path relative to the context path
   * @return the normalized path
   */
  static String normalizePath(String path) {
    if (path == null || path.isEmpty()) {
      return "";
    }
    StringBuilder out = new StringBuilder(path.length());
    for (String segment : path.split("/", -1)) {
      int semicolon = segment.indexOf(';');
      String clean = semicolon >= 0 ? segment.substring(0, semicolon) : segment;
      if (clean.isEmpty()) {
        // Collapses the leading slash, duplicate slashes and a trailing slash in one pass.
        continue;
      }
      out.append('/').append(clean);
    }
    return out.length() == 0 ? "/" : out.toString();
  }

  /**
   * Returns whether the request path targets the protected endpoint. A path matches when it equals
   * the protected path exactly or is a child of it, but never when it merely shares a prefix (so
   * {@code /internal/audit-logs-evil} is not protected).
   *
   * @param path the request URI path
   * @return {@code true} when the path is protected
   */
  private boolean isProtectedPath(String path) {
    if (path == null) {
      return false;
    }
    return path.equals(PROTECTED_PATH) || path.startsWith(PROTECTED_PATH + "/");
  }

  /**
   * Compares two strings in a way that does not short-circuit on the first differing character, to
   * avoid leaking information about the configured key through response timing.
   *
   * @param expected the configured key; never {@code null}
   * @param provided the value supplied by the caller; may be {@code null}
   * @return {@code true} when both values are equal
   */
  private boolean constantTimeEquals(String expected, String provided) {
    if (provided == null) {
      return false;
    }
    return java.security.MessageDigest.isEqual(
        expected.getBytes(java.nio.charset.StandardCharsets.UTF_8),
        provided.getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }

  private void sendError(HttpServletResponse response, HttpStatus status, String message)
      throws IOException {
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.getWriter().write("{\"error\":\"" + message + "\"}");
  }
}
