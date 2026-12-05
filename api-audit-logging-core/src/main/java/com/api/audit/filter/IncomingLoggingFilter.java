package com.api.audit.filter;

import com.api.audit.config.AuditLoggingProperties;
import com.api.audit.context.AuditRequestAttributes;
import com.api.audit.context.CorrelationContext;
import com.api.audit.util.TraceContext;
import com.api.audit.event.ApiLogEvent;
import com.api.audit.model.AuditLogRecord;
import com.api.audit.policy.AuditDecision;
import com.api.audit.policy.AuditDecisionEngine;
import com.api.audit.policy.CaptureMode;
import com.api.audit.policy.SamplingStrategy;
import com.api.audit.spi.AuditMetrics;
import com.api.audit.spi.ServletAuditRequest;
import com.api.audit.util.AuditMetadataFormatter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Servlet filter responsible for capturing inbound HTTP requests and responses for auditing.
 *
 * <p>This filter performs four critical functions:
 *
 * <ol>
 *   <li><b>Decision:</b> asks the {@link AuditDecisionEngine} whether the request should be audited
 *       and, if so, with which description, tags, and {@link CaptureMode}. Non-audited requests
 *       return immediately without allocating request or response wrappers, so the filter is
 *       effectively free for traffic that is not being audited.
 *   <li><b>Correlation Tracking:</b> extracts or generates a {@code X-Correlation-ID} and populates
 *       the SLF4J MDC for distributed tracing.
 *   <li><b>Payload Caching:</b> wraps the request and response to allow streams to be read multiple
 *       times (once by business logic, once by this filter). Wrappers are only created when the
 *       request is being audited.
 *   <li><b>Asynchronous Auditing:</b> publishes an {@link ApiLogEvent} containing an {@link
 *       AuditLogRecord} once the response is available.
 * </ol>
 *
 * <p><b>Backward compatibility:</b> the annotation-based flow is preserved. When a controller is
 * annotated with {@code @AuditLog}, the {@link com.api.audit.interceptor.AuditLogInterceptor} sets
 * a request attribute, the {@link com.api.audit.policy.AnnotationAuditPolicy} turns it into a
 * decision, and this filter captures the request exactly as before. Path-based auditing is an
 * additional, opt-in decision source that requires no application code changes.
 *
 * @author Puneet Swarup
 */
@Slf4j
public class IncomingLoggingFilter extends OncePerRequestFilter {

  private final ApplicationEventPublisher publisher;
  private final String appName;
  private final AuditLoggingProperties properties;
  private final AuditDecisionEngine decisionEngine;
  private final SamplingStrategy samplingStrategy;
  private final AuditMetrics auditMetrics;
  private final AntPathMatcher pathMatcher = new AntPathMatcher();

  /**
   * Creates the filter.
   *
   * @param publisher publishes audit events to the async listener
   * @param appName the service name recorded on every audit record
   * @param properties the library configuration properties
   * @param decisionEngine resolves whether a request is audited
   */
  public IncomingLoggingFilter(
      ApplicationEventPublisher publisher,
      String appName,
      AuditLoggingProperties properties,
      AuditDecisionEngine decisionEngine,
      SamplingStrategy samplingStrategy,
      AuditMetrics auditMetrics) {
    this.publisher = publisher;
    this.appName = appName;
    this.properties = properties;
    this.decisionEngine = decisionEngine;
    this.samplingStrategy = samplingStrategy;
    this.auditMetrics = auditMetrics;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    String path = pathWithinApplication(request);
    return isExcluded(path) || !isIncluded(path);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest req, HttpServletResponse res, FilterChain chain)
      throws ServletException, IOException {

    String path = pathWithinApplication(req);
    AuditDecision decision = decisionEngine.decide(new ServletAuditRequest(req), path);
    boolean annotationMayApply = properties.getPolicies().getAnnotation().isEnabled();

    if (!decision.isAudit() && !annotationMayApply) {
      // Not audited: do not allocate wrappers, do not touch MDC. Keep the request path cheap.
      chain.doFilter(req, res);
      return;
    }

    HttpServletRequest reqToUse = prepareRequestWrapper(req, decision.getCaptureMode());
    CappedCachingResponseWrapper resWrap =
        new CappedCachingResponseWrapper(res, properties.getCapture().getMaxBodySize());

    String previousCorrelationId = MDC.get(CorrelationContext.CORRELATION_ID_HEADER);
    initializeMdc(req);
    long startTime = System.currentTimeMillis();
    Exception failure = null;

    try {
      chain.doFilter(reqToUse, resWrap);
    } catch (IOException | ServletException | RuntimeException ex) {
      failure = ex;
      throw ex;
    } finally {
      try {
        // A writer-based body sits in the encoder buffer until something drains it, so do that first
        // and unconditionally: otherwise a response that is not audited (or not textual) reaches the
        // client with no body at all.
        resWrap.flushWriter();
        // Phase 2 decision: the annotation interceptor has run by now, so the engine can see the
        // AUDIT_LOG_ENABLED attribute and produce the final decision. When the annotation policy is
        // disabled nothing can have changed since the first decision, so it is reused rather than
        // recomputed for every request.
        AuditDecision finalDecision =
            annotationMayApply
                ? decisionEngine.decide(new ServletAuditRequest(req), path)
                : decision;
        if (finalDecision.isAudit()) {
          processAuditCapture(reqToUse, req, resWrap, startTime, failure, finalDecision);
        }
      } catch (RuntimeException ex) {
        // Never let audit bookkeeping replace the application's own outcome: an exception thrown here
        // would mask the real failure and change the response the client sees.
        log.error("[AuditLog] post-response audit capture failed: {}", ex.getMessage());
      } finally {
        restoreMdc(previousCorrelationId);
      }
    }
  }

  /**
   * Returns the request path with the servlet context path removed.
   *
   * <p>{@link HttpServletRequest#getRequestURI()} includes the context path, so an application
   * deployed under one (for example a WAR at {@code /orders}) would report {@code
   * /orders/api/v1/payments} and never match a rule written as {@code /api/**}. Stripping the
   * context path makes inclusion, exclusion and path-based rules behave identically whether the
   * application runs at the root or under a context path.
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
      String stripped = uri.substring(contextPath.length());
      return stripped.isEmpty() ? "/" : stripped;
    }
    return uri;
  }

  /**
   * Restores the MDC to the state it had before this filter ran.
   *
   * <p>Only the correlation ID key is touched. Clearing the whole MDC would discard entries the
   * host application put there (trace ids, tenant, user), which this filter has no right to remove.
   *
   * @param previousCorrelationId the correlation ID value present before the filter, or {@code
   *     null} when there was none
   */
  private static void restoreMdc(String previousCorrelationId) {
    if (previousCorrelationId == null) {
      MDC.remove(CorrelationContext.CORRELATION_ID_HEADER);
    } else {
      MDC.put(CorrelationContext.CORRELATION_ID_HEADER, previousCorrelationId);
    }
  }

  private HttpServletRequest prepareRequestWrapper(HttpServletRequest req, CaptureMode mode)
      throws IOException {
    if (mode == CaptureMode.METADATA_ONLY) {
      // Bodies are not captured, so there is no need to eagerly buffer them.
      return req;
    }
    String contentType = req.getContentType();
    String method = req.getMethod();
    boolean isMultipart =
        contentType != null && contentType.toLowerCase().contains("multipart/form-data");
    boolean isUpload =
        isMultipart
            || "POST".equalsIgnoreCase(method)
            || "PUT".equalsIgnoreCase(method)
            || "PATCH".equalsIgnoreCase(method);
    if (isUpload && !isMultipart) {
      long declaredLength = req.getContentLengthLong();
      int maxBodySize = properties.getCapture().getMaxBodySize();
      if (declaredLength >= 0 && declaredLength <= maxBodySize) {
        // Small enough to keep in full, and the application reads a re-readable copy.
        return new EagerRequestWrapper(req);
      }
      // Either the body is larger than the capture limit, or its length is not declared at all
      // (chunked, HTTP/2). Both cases used to lose the body entirely. The tee copies a bounded prefix
      // as the application reads and never buffers more than maxBodySize, so the client cannot force
      // an unbounded allocation.
      return new TeeRequestWrapper(req, maxBodySize);
    }
    return req;
  }

  private boolean isIncluded(String path) {
    return properties.getCapture().getIncludedPaths().stream()
        .anyMatch(pattern -> pathMatcher.match(pattern, path));
  }

  private boolean isExcluded(String path) {
    return properties.getCapture().getExcludedPaths().stream()
        .anyMatch(pattern -> pathMatcher.match(pattern, path));
  }

  private void initializeMdc(HttpServletRequest req) {
    String cid = sanitizeCorrelationId(req.getHeader(CorrelationContext.CORRELATION_ID_HEADER));
    MDC.put(
        CorrelationContext.CORRELATION_ID_HEADER, cid != null ? cid : UUID.randomUUID().toString());
  }

  /**
   * Sanitises an inbound correlation ID before it is placed in the MDC and persisted.
   *
   * <p>The header is caller-controlled, so it is clamped in length and restricted to a safe
   * character set to prevent log injection, MDC pollution, and oversized records. A value that is
   * blank or contains only unsafe characters is discarded so a fresh UUID is generated instead.
   *
   * @param raw the raw header value; may be {@code null}
   * @return a safe value, or {@code null} when none could be derived
   */
  static String sanitizeCorrelationId(String raw) {
    if (raw == null) {
      return null;
    }
    String trimmed = raw.strip();
    if (trimmed.isEmpty()) {
      return null;
    }
    StringBuilder safe = new StringBuilder(Math.min(trimmed.length(), 128));
    for (int i = 0; i < trimmed.length() && safe.length() < 128; i++) {
      char c = trimmed.charAt(i);
      boolean allowed =
          (c >= 'a' && c <= 'z')
              || (c >= 'A' && c <= 'Z')
              || (c >= '0' && c <= '9')
              || c == '-'
              || c == '_'
              || c == '.'
              || c == ':';
      if (allowed) {
        safe.append(c);
      }
    }
    return safe.length() == 0 ? null : safe.toString();
  }

  private void processAuditCapture(
      HttpServletRequest auditReq,
      HttpServletRequest originalReq,
      CappedCachingResponseWrapper resWrap,
      long startTime,
      Exception failure,
      AuditDecision decision) {
    try {
      AuditLogRecord record =
          assembleAuditRecord(auditReq, originalReq, resWrap, startTime, failure, decision);
      if (!samplingStrategy.shouldStore(record)) {
        // Sampled out: record the drop and skip publishing.
        auditMetrics.recordDropped("SAMPLED", record);
        return;
      }
      publisher.publishEvent(new ApiLogEvent(record));
    } catch (Exception e) {
      log.error(
          "Audit Logging failed for correlationId {}: {}",
          MDC.get(CorrelationContext.CORRELATION_ID_HEADER),
          e.getMessage());
    }
  }

  /**
   * Maps request and response data into an immutable {@link AuditLogRecord}. Note: masking is NOT
   * applied here — it happens in {@link com.api.audit.listener.ApiLogListener} so all storage
   * backends benefit from it automatically.
   */
  private AuditLogRecord assembleAuditRecord(
      HttpServletRequest auditReq,
      HttpServletRequest originalReq,
      CappedCachingResponseWrapper resWrap,
      long start,
      Exception failure,
      AuditDecision decision) {

    CaptureMode mode = decision.getCaptureMode();
    boolean captureHeaders = mode == CaptureMode.FULL || mode == CaptureMode.METADATA_ONLY;
    boolean captureBodies = mode == CaptureMode.FULL || mode == CaptureMode.BODY_ONLY;
    // Resolved once and pinned to the request: an inner tracing filter may clear the MDC before this
    // record is built.
    TraceContext.TraceIds traceIds = TraceContext.resolveAndPin(auditReq);

    return AuditLogRecord.builder()
        .serviceName(appName)
        .type(failure == null ? "INCOMING" : "INCOMING_ERROR")
        .method(auditReq.getMethod())
        .description(resolveDescription(auditReq, decision))
        .url(auditReq.getRequestURI())
        .queryString(auditReq.getQueryString())
        .requestHeaders(
            captureHeaders
                ? AuditMetadataFormatter.requestHeaders(
                    auditReq, properties.getCapture().getMaxHeaderSize())
                : null)
        .responseHeaders(
            captureHeaders
                ? AuditMetadataFormatter.responseHeaders(
                    resWrap, properties.getCapture().getMaxHeaderSize())
                : null)
        .httpStatus(resWrap.getStatus())
        .duration(System.currentTimeMillis() - start)
        .timestamp(LocalDateTime.now())
        .traceId(traceIds.traceId())
        .spanId(traceIds.spanId())
        .parentSpanId(traceIds.parentSpanId())
        .correlationId(MDC.get(CorrelationContext.CORRELATION_ID_HEADER))
        .clientIp(AuditMetadataFormatter.clientIp(auditReq))
        .userAgent(auditReq.getHeader("User-Agent"))
        .principalName(AuditMetadataFormatter.principalName(auditReq))
        .errorType(failure == null ? null : failure.getClass().getName())
        .errorMessage(failure == null ? null : failure.getMessage())
        .requestBody(captureBodies ? extractRequestBody(originalReq, auditReq) : null)
        .responseBody(captureBodies ? extractResponseBody(resWrap) : null)
        .tags(decision.getTags())
        .build();
  }

  /**
   * Resolves the description for the record. Precedence: the policy engine's description (path rule
   * or annotation) wins; otherwise fall back to a synthetic {@code "<METHOD> <path>"} label.
   */
  private String resolveDescription(HttpServletRequest req, AuditDecision decision) {
    if (decision.getDescription() != null && !decision.getDescription().isBlank()) {
      return decision.getDescription();
    }
    Object annotated = req.getAttribute(AuditRequestAttributes.AUDIT_LOG_DESC);
    if (annotated != null && !annotated.toString().isBlank()) {
      return annotated.toString();
    }
    return req.getMethod() + " " + req.getRequestURI();
  }

  private String extractRequestBody(HttpServletRequest req, HttpServletRequest wrappedReq) {
    String contentType = req.getContentType();
    boolean isMultipart =
        contentType != null && contentType.toLowerCase().contains("multipart/form-data");

    if (isMultipart) {
      String params = formatParameterMap(req.getParameterMap());
      return "[MULTIPART] " + (params.isEmpty() ? "File Content Only" : params);
    }

    if (contentType != null
        && contentType.toLowerCase().contains("x-www-form-urlencoded")
        && !(wrappedReq instanceof TeeRequestWrapper)) {
      // The container parses these parameters off the request stream, so the wrapper never sees the
      // bytes. Rebuilding the body from the parameter map keeps the record faithful.
      //
      // This branch is deliberately skipped for a tee'd request: the body was too large or its length
      // was undeclared, and an uncapped parameter map would defeat the capture limit the tee exists to
      // enforce. Those fall through to the bounded prefix below.
      String params = formatParameterMap(req.getParameterMap());
      return params.isEmpty()
          ? "[REQUEST BODY NOT CAPTURED: form parameters were not parsed by the container]"
          : params;
    }

    if (wrappedReq instanceof TeeRequestWrapper tee) {
      String prefix = new String(tee.getCaptured(), StandardCharsets.UTF_8);
      if (tee.isTruncated()) {
        // A prefix cut mid-character leaves replacement characters; drop them so the record does not
        // end in a mojibake artefact.
        prefix = prefix.replaceAll("\\uFFFD+$", "");
        return prefix
            + "\n[TRUNCATED: request body was at least "
            + tee.getTotalRead()
            + " bytes, only the first "
            + tee.getMaxBytes()
            + " bytes were captured]";
      }
      if (tee.getTotalRead() > 0) {
        return prefix;
      }
      // No bytes passed through the wrapper yet. State the fact rather than claiming the application
      // ignored a body: for an async request the body is read after this filter returns.
      return req.isAsyncStarted()
          ? "[REQUEST BODY NOT CAPTURED: body was read after the audit wrapper returned"
              + " (async dispatch)]"
          : "[REQUEST BODY NOT CAPTURED: no body bytes passed through the audit wrapper]";
    }

    if (wrappedReq instanceof EagerRequestWrapper eager) {
      byte[] body = eager.getBody();
      int maxBodySize = properties.getCapture().getMaxBodySize();
      return body.length > maxBodySize
          ? "[REQUEST TOO LARGE: " + body.length + " bytes]"
          : new String(body, StandardCharsets.UTF_8);
    }

    return "[NOT CACHED]";
  }

  private String extractResponseBody(CappedCachingResponseWrapper resWrap) {
    String resType = resWrap.getContentType();

    if (resType == null) {
      return "[NO CONTENT TYPE]";
    }

    String lower = resType.toLowerCase();

    if (lower.contains("text/event-stream")
        || lower.contains("application/stream")
        || lower.contains("application/octet-stream")
        || lower.contains("multipart/")) {
      return "[STREAMING CONTENT NOT LOGGED]";
    }

    boolean isTextual = lower.contains("json") || lower.contains("text") || lower.contains("xml");

    if (!isTextual) {
      return "[NON-TEXTUAL CONTENT NOT LOGGED]";
    }

    String body = new String(resWrap.getContentAsByteArray(), resWrap.charset());
    if (resWrap.isTruncated()) {
      // The retained prefix can end mid-character; drop the replacement characters that produces so
      // the record never ends in a mojibake artefact.
      body = body.replaceAll("\uFFFD+$", "");
      return body
          + "\n[TRUNCATED: response body was "
          + resWrap.getContentSize()
          + " bytes, only the first "
          + resWrap.getMaxBytes()
          + " bytes were captured]";
    }
    return body;
  }

  private String formatParameterMap(Map<String, String[]> parameterMap) {
    if (parameterMap == null || parameterMap.isEmpty()) return "";
    return parameterMap.entrySet().stream()
        .map(entry -> entry.getKey() + "=" + String.join(",", entry.getValue()))
        .collect(Collectors.joining("&"));
  }
}
