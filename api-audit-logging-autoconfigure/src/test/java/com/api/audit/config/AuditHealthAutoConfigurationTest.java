package com.api.audit.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.api.audit.flush.AuditSinkFlusher;
import com.api.audit.spi.AuditFlushable;
import com.api.audit.spi.AuditLogStore;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class AuditHealthAutoConfigurationTest {

  private final AuditLogStore store = record -> {};

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(AuditHealthAutoConfiguration.class));

  @Test
  @DisplayName("GIVEN a store WHEN the context starts THEN the indicator is registered")
  void registersTheIndicator() {
    runner
        .withBean("auditLogStore", AuditLogStore.class, () -> store)
        .run(context -> assertThat(context).hasBean("auditLogHealthIndicator"));
  }

  @Test
  @DisplayName("GIVEN no store WHEN the context starts THEN no indicator appears")
  void backsOffWithoutAStore() {
    runner.run(context -> assertThat(context).doesNotHaveBean("auditLogHealthIndicator"));
  }

  @Test
  @DisplayName("GIVEN a store WHEN health is read THEN it is up and names the store")
  void reportsUpWithTheStore() {
    runner
        .withBean("auditLogStore", AuditLogStore.class, () -> store)
        .run(
            context -> {
              Health health =
                  context.getBean("auditLogHealthIndicator", HealthIndicator.class).health();
              assertThat(health.getStatus().getCode()).isEqualTo("UP");
              assertThat(health.getDetails()).containsKey("store");
              assertThat(health.getDetails().get("buffered")).isEqualTo(0);
            });
  }

  @Test
  @DisplayName("GIVEN buffered records WHEN health is read THEN the count is reported")
  void reportsTheBufferedCount() {
    AuditFlushable sink =
        new AuditFlushable() {
          @Override
          public void flush() {}

          @Override
          public int buffered() {
            return 42;
          }
        };

    runner
        .withBean("auditLogStore", AuditLogStore.class, () -> store)
        .withBean("auditSinkFlusher", AuditSinkFlusher.class, () -> new AuditSinkFlusher(List.of(sink), 60_000))
        .run(
            context -> {
              Health health =
                  context.getBean("auditLogHealthIndicator", HealthIndicator.class).health();
              assertThat(health.getDetails().get("buffered")).isEqualTo(42);
            });
  }
}
