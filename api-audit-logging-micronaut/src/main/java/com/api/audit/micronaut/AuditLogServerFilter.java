package com.api.audit.micronaut;

import com.api.audit.model.AuditLogRecord;
import com.api.audit.spi.AuditLogStore;
import io.micronaut.core.order.Ordered;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.annotation.ResponseFilter;
import io.micronaut.http.annotation.ServerFilter;
import io.micronaut.http.filter.ServerFilterPhase;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * Captures inbound HTTP requests as audit records.
 *
 * <p>Uses Micronaut's {@code @RequestFilter}/{@code @ResponseFilter} pair rather than a {@code
 * HttpServerFilter} chain: the request and response are seen separately, which is what an audit record needs —
 * the method and path before the handler runs, the status and the failure after it.
 *
 * <p><b>It never throws.</b> An audit failure must not become a request failure, so every path is wrapped. The
 * one thing it does do is keep the timing honest: the start time is taken on the request filter and the record
 * is written on the response filter, including when the handler threw.
 *
 * @author Puneet Swarup
 */
@Singleton
@ServerFilter(ServerFilter.MATCH_ALL_PATTERN)
public class AuditLogServerFilter implements Ordered {

  private static final Logger LOG = LoggerFactory.getLogger(AuditLogServerFilter.class);
  private static final String START_ATTRIBUTE = "AUDIT_LOG_START";

  private final AuditLoggingConfiguration configuration;
  private final AuditRecordFactory recordFactory;
  private final AuditLogStore store;

  /**
   * Creates the filter.
   *
   * @param configuration the adapter configuration
   * @param recordFactory builds the records
   * @param store the store records are written to
   */
  public AuditLogServerFilter(
      AuditLoggingConfiguration configuration,
      AuditRecordFactory recordFactory,
      AuditLogStore store) {
    this.configuration = configuration;
    this.recordFactory = recordFactory;
    this.store = store;
  }

  /**
   * Records the start time and propagates the correlation id for the request.
   *
   * @param request the inbound request
   */
  @RequestFilter
  public void begin(HttpRequest<?> request) {
    try {
      if (!configuration.shouldAudit(request.getPath())) {
        return;
      }
      request.setAttribute(START_ATTRIBUTE, System.currentTimeMillis());
      String correlationId = request.getHeaders().get("X-Correlation-Id");
      if (correlationId != null && !correlationId.isBlank()) {
        MDC.put("correlationId", correlationId);
      }
    } catch (RuntimeException ex) {
      LOG.debug("[AuditLog] could not start an audit record: {}", ex.getMessage());
    }
  }

  /**
   * Writes the record when the response is ready.
   *
   * @param request the inbound request
   * @param response the response
   */
  @ResponseFilter
  public void complete(HttpRequest<?> request, MutableHttpResponse<?> response) {
    try {
      if (!configuration.shouldAudit(request.getPath())) {
        return;
      }
      Long started = request.getAttribute(START_ATTRIBUTE, Long.class).orElse(null);
      long duration = started == null ? 0L : System.currentTimeMillis() - started;
      AuditLogRecord record = recordFactory.inbound(request, response, duration, null);
      store.save(record);
    } catch (RuntimeException ex) {
      LOG.error("[AuditLog] failed to record an inbound request: {}", ex.getMessage());
    } finally {
      MDC.remove("correlationId");
    }
  }

  /**
   * Runs early, so the start time is taken before application filters that may be slow.
   *
   * @return the order
   */
  @Override
  public int getOrder() {
    return ServerFilterPhase.FIRST.order();
  }
}
