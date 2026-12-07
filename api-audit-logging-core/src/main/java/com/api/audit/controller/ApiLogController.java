package com.api.audit.controller;

import com.api.audit.model.AuditLogRecord;
import com.api.audit.query.AuditLogPage;
import com.api.audit.query.AuditLogQuery;
import com.api.audit.spi.AuditLogSearchStore;
import java.time.LocalDateTime;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal REST controller providing paginated access to persisted audit logs.
 *
 * <p>Protected by {@link com.api.audit.filter.AuditLogSecurityFilter} — every request must include
 * a valid {@code X-Audit-Api-Key} header. See {@code audit.logging.internal.api-key}.
 *
 * <p>This controller is the only place that knows about HTTP pagination. It accepts a Spring MVC
 * {@link Pageable} from the request, converts it into the framework-neutral {@link AuditLogQuery},
 * and returns the framework-neutral {@link AuditLogPage}. The storage SPI stays free of
 * web/framework concerns.
 *
 * @author Puneet Swarup
 */
@Slf4j
@RestController
@RequestMapping(ApiLogController.INTERNAL_ENDPOINT_PATH)
@RequiredArgsConstructor
public class ApiLogController {

  /** The endpoint this controller serves. */
  public static final String INTERNAL_ENDPOINT_PATH = "/internal/audit-logs";

  private static final int DEFAULT_PAGE_SIZE = 20;

  /** Upper bound on a PII scan, so the endpoint cannot be used to read the whole table. */
  private static final int MAX_PII_SCAN = 5_000;

  private final AuditLogSearchStore searchStore;
  private final com.api.audit.config.AuditLoggingProperties properties;
  private final org.springframework.context.ApplicationEventPublisher publisher;

  @org.springframework.beans.factory.annotation.Value("${spring.application.name:unknown-service}")
  private String appName;

  /**
   * Retrieves a paginated list of audit logs based on optional search criteria. All filter
   * parameters are optional. Omitted parameters are excluded from the query.
   *
   * @param correlationId exact correlation ID filter
   * @param start inclusive lower bound on timestamp
   * @param end inclusive upper bound on timestamp
   * @param type exact log type filter
   * @param url substring URL filter
   * @param serviceName exact service name filter
   * @param method exact HTTP method filter
   * @param httpStatus exact HTTP status filter
   * @param clientIp exact client IP filter
   * @param principalName exact principal name filter
   * @param errorType exact error type filter
   * @param tagKey required tag key
   * @param tagValue required tag value (used with {@code tagKey})
   * @param pageable HTTP pagination and sorting instructions
   * @return a page of matching audit records
   */
  @GetMapping
  public ResponseEntity<AuditLogPage<AuditLogRecord>> getLogs(
      @RequestParam(name = "correlationId", required = false) String correlationId,
      @RequestParam(name = "start", required = false)
          @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
          LocalDateTime start,
      @RequestParam(name = "end", required = false)
          @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
          LocalDateTime end,
      @RequestParam(name = "type", required = false) String type,
      @RequestParam(name = "url", required = false) String url,
      @RequestParam(name = "serviceName", required = false) String serviceName,
      @RequestParam(name = "method", required = false) String method,
      @RequestParam(name = "httpStatus", required = false) Integer httpStatus,
      @RequestParam(name = "clientIp", required = false) String clientIp,
      @RequestParam(name = "principalName", required = false) String principalName,
      @RequestParam(name = "errorType", required = false) String errorType,
      @RequestParam(name = "tagKey", required = false) String tagKey,
      @RequestParam(name = "tagValue", required = false) String tagValue,
      @PageableDefault(size = 20, sort = "timestamp", direction = Sort.Direction.ASC)
          Pageable pageable,
      jakarta.servlet.http.HttpServletRequest request) {

    AuditLogQuery query =
        AuditLogQuery.builder()
            .correlationId(correlationId)
            .start(start)
            .end(end)
            .type(type)
            .url(url)
            .serviceName(serviceName)
            .method(method)
            .httpStatus(httpStatus)
            .clientIp(clientIp)
            .principalName(principalName)
            .errorType(errorType)
            .tagKey(tagKey)
            .tagValue(tagValue)
            .page(pageable.isPaged() ? pageable.getPageNumber() : 0)
            .size(effectivePageSize(pageable))
            .sortBy(resolveSortField(pageable))
            .sortAscending(resolveSortAscending(pageable))
            .build();

    AuditLogPage<AuditLogRecord> page = searchStore.search(query);
    publishAccessRecord(page, request);
    return ResponseEntity.ok(page);
  }

  /** The name of the key that authorised the read, so the record says who read the trail. */
  private String resolveCaller(jakarta.servlet.http.HttpServletRequest request) {
    if (request == null) {
      return null;
    }
    Object caller =
        request.getAttribute(
            com.api.audit.filter.AuditLogSecurityFilter.CALLER_IDENTITY_ATTRIBUTE);
    return caller instanceof String identity ? identity : null;
  }

  /** The address the security filter resolved, so the access record names the caller it saw. */
  private String resolveClientAddress(jakarta.servlet.http.HttpServletRequest request) {
    if (request == null) {
      return null;
    }
    Object resolved =
        request.getAttribute(
            com.api.audit.filter.AuditLogSecurityFilter.CLIENT_ADDRESS_ATTRIBUTE);
    return resolved instanceof String address ? address : request.getRemoteAddr();
  }

  /**
   * Reports the personal identifiers found in recent records, so an operator can see what the audit log is
   * actually storing — including fields nobody thought to mask.
   *
   * @param limit how many recent records to scan
   * @param request the request, for the access record
   * @return the report
   */
  @GetMapping("/pii-report")
  public ResponseEntity<PiiReport> piiReport(
      @RequestParam(name = "limit", defaultValue = "500") int limit,
      jakarta.servlet.http.HttpServletRequest request) {
    int capped = Math.min(Math.max(limit, 1), MAX_PII_SCAN);
    AuditLogPage<AuditLogRecord> page =
        searchStore.search(
            AuditLogQuery.builder().size(capped).page(0).sortBy("timestamp").sortAscending(false).build());

    Map<String, Integer> counts = new java.util.LinkedHashMap<>();
    Map<String, Map<String, Integer>> fields = new java.util.LinkedHashMap<>();
    for (AuditLogRecord record : page.getContent()) {
      scanField(fields, counts, "url", record.getUrl());
      scanField(fields, counts, "requestBody", record.getRequestBody());
      scanField(fields, counts, "responseBody", record.getResponseBody());
      scanField(fields, counts, "errorMessage", record.getErrorMessage());
      scanField(fields, counts, "userAgent", record.getUserAgent());
      scanField(fields, counts, "principalName", record.getPrincipalName());
      if (record.getTags() != null) {
        record.getTags().forEach((key, value) -> scanField(fields, counts, "tags." + key, value));
      }
    }
    publishAccessRecord(page, request);
    return ResponseEntity.ok(
        new PiiReport(page.getContent().size(), counts, fields, page.getTotalElements() > capped));
  }

  /** Scans one field and folds the counts into the report. */
  private void scanField(
      Map<String, Map<String, Integer>> fields, Map<String, Integer> counts, String name, String value) {
    Map<com.api.audit.mask.SensitiveValueMasker.Kind, Integer> found =
        com.api.audit.mask.PiiScanner.scan(value);
    if (found.isEmpty()) {
      return;
    }
    Map<String, Integer> perField = fields.computeIfAbsent(name, key -> new java.util.LinkedHashMap<>());
    found.forEach(
        (kind, count) -> {
          perField.merge(kind.name(), count, Integer::sum);
          counts.merge(kind.name(), count, Integer::sum);
        });
  }

  /**
   * Caps the page size a caller may request. A caller asking for more than the cap is served at the
   * cap rather than rejected, so a legitimate script still gets usable data.
   */
  private int effectivePageSize(Pageable pageable) {
    int requested = pageable.isPaged() ? pageable.getPageSize() : DEFAULT_PAGE_SIZE;
    if (requested <= 0) {
      return DEFAULT_PAGE_SIZE;
    }
    int max = properties.getInternal().getMaxPageSize();
    return max > 0 ? Math.min(requested, max) : DEFAULT_PAGE_SIZE;
  }

  /**
   * Records that the audit trail was read. Access to the audit log is the one action someone holding
   * the API key would most want to leave no trace of, so it is audited like any other call.
   */
  private void publishAccessRecord(
      AuditLogPage<AuditLogRecord> page, jakarta.servlet.http.HttpServletRequest request) {
    if (!properties.getInternal().isAuditAccess()) {
      return;
    }
    try {
      java.util.Map<String, String> tags = new java.util.LinkedHashMap<>();
      tags.put("results", String.valueOf(page.getContent().size()));
      tags.put("total", String.valueOf(page.getTotalElements()));
      tags.put("authSource", "internal-api-key");
      publisher.publishEvent(
          new com.api.audit.event.ApiLogEvent(
              AuditLogRecord.builder()
                  .serviceName(appName)
                  .type("AUDIT_ACCESS")
                  .description("Read of the internal audit endpoint")
                  .url(INTERNAL_ENDPOINT_PATH)
                  .queryString(request == null ? null : request.getQueryString())
                  .clientIp(resolveClientAddress(request))
                  .principalName(resolveCaller(request))
                  .correlationId(org.slf4j.MDC.get(com.api.audit.context.CorrelationContext.CORRELATION_ID_HEADER))
                  .httpStatus(200)
                  .tags(tags)
                  .timestamp(java.time.LocalDateTime.now())
                  .build()));
    } catch (RuntimeException ex) {
      // Never let the audit of an audit read break the read itself.
      log.error("[AuditLog] failed to record access to the internal endpoint: {}", ex.getMessage());
    }
  }

  private String resolveSortField(Pageable pageable) {
    Sort sort = pageable.getSort();
    if (sort.isUnsorted()) {
      return "timestamp";
    }
    return sort.iterator().next().getProperty();
  }

  private boolean resolveSortAscending(Pageable pageable) {
    Sort sort = pageable.getSort();
    if (sort.isUnsorted()) {
      return true;
    }
    return sort.iterator().next().isAscending();
  }
}
