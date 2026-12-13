package com.api.audit.config;

import com.api.audit.flush.AuditSinkFlusher;
import com.api.audit.spi.AuditLogStore;
import java.util.Optional;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;

/**
 * Exposes the audit pipeline on the Actuator health endpoint.
 *
 * <p><b>What it reports and why:</b> "is the audit log working" is not answered by the host being up. The
 * indicator reports which store is handling records and how many are waiting to be written — a number that
 * grows without bound is the earliest sign that a sink is failing, and it is invisible in logs until the
 * buffer is already large.
 *
 * <p>It reports {@code UP} as long as a store is registered. A store that is throwing is already recorded by
 * the metrics and logged by the pipeline; marking the whole application unhealthy because a sink is down would
 * take the host out of service for a problem the pipeline is designed to survive.
 *
 * @author Puneet Swarup
 */
@AutoConfiguration(afterName = "com.api.audit.config.LoggingAutoConfiguration")
@ConditionalOnClass(HealthIndicator.class)
@ConditionalOnBean(AuditLogStore.class)
public class AuditHealthAutoConfiguration {

  /**
   * Creates the health indicator.
   *
   * @param store the configured store
   * @param flusher the flusher, when a buffered sink is in use
   * @return the indicator
   */
  @Bean
  @ConditionalOnMissingBean(name = "auditLogHealthIndicator")
  public HealthIndicator auditLogHealthIndicator(
      AuditLogStore store, @Lazy Optional<AuditSinkFlusher> flusher) {
    return () -> {
      int buffered = flusher.map(AuditSinkFlusher::buffered).orElse(0);
      Health.Builder builder =
          Health.up()
              .withDetail("store", store.getClass().getSimpleName())
              .withDetail("buffered", buffered);
      if (buffered > 0) {
        builder.withDetail("note", "records are buffered; the scheduled flush will write them");
      }
      return builder.build();
    };
  }
}
