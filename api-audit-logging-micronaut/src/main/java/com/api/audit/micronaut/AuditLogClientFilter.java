package com.api.audit.micronaut;

import com.api.audit.model.AuditLogRecord;
import com.api.audit.spi.AuditLogStore;
import io.micronaut.core.order.Ordered;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.ClientFilter;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.annotation.ResponseFilter;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * Captures outbound HTTP client calls as audit records.
 *
 * <p>Only registered when {@code audit.logging.capture-outbound} is true, because an application that makes
 * thousands of internal calls per request does not want them all audited.
 *
 * <p>The correlation id is propagated on the way out, so a downstream service's records join up with this one's.
 *
 * @author Puneet Swarup
 */
@Singleton
@ClientFilter("/**")
public class AuditLogClientFilter implements Ordered {

  private static final Logger LOG = LoggerFactory.getLogger(AuditLogClientFilter.class);
  private static final String START_ATTRIBUTE = "AUDIT_LOG_CLIENT_START";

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
  public AuditLogClientFilter(
      AuditLoggingConfiguration configuration,
      AuditRecordFactory recordFactory,
      AuditLogStore store) {
    this.configuration = configuration;
    this.recordFactory = recordFactory;
    this.store = store;
  }

  /**
   * Stamps the start time and propagates the correlation id.
   *
   * @param request the outbound request
   */
  @RequestFilter
  public void begin(MutableHttpRequest<?> request) {
    try {
      if (!configuration.isEnabled() || !configuration.isCaptureOutbound()) {
        return;
      }
      request.setAttribute(START_ATTRIBUTE, System.currentTimeMillis());
      String correlationId = MDC.get("correlationId");
      if (correlationId != null
          && !correlationId.isBlank()
          && !request.getHeaders().contains("X-Correlation-Id")) {
        request.header("X-Correlation-Id", correlationId);
      }
    } catch (RuntimeException ex) {
      LOG.debug("[AuditLog] could not start an outbound audit record: {}", ex.getMessage());
    }
  }

  /**
   * Writes the outbound record.
   *
   * @param request the outbound request
   * @param response the response
   */
  @ResponseFilter
  public void complete(HttpRequest<?> request, MutableHttpResponse<?> response) {
    try {
      if (!configuration.isEnabled() || !configuration.isCaptureOutbound()) {
        return;
      }
      Long started = request.getAttribute(START_ATTRIBUTE, Long.class).orElse(null);
      long duration = started == null ? 0L : System.currentTimeMillis() - started;
      AuditLogRecord record = recordFactory.outbound(request, response, duration, null);
      store.save(record);
    } catch (RuntimeException ex) {
      LOG.error("[AuditLog] failed to record an outbound request: {}", ex.getMessage());
    }
  }

  /**
   * Runs after the correlation filter, so the header it sets is not overwritten.
   *
   * @return the order
   */
  @Override
  public int getOrder() {
    return Ordered.LOWEST_PRECEDENCE - 100;
  }
}
