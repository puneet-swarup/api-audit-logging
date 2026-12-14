package com.api.audit.micronaut;

import static org.assertj.core.api.Assertions.assertThat;

import com.api.audit.query.AuditLogQuery;
import com.api.audit.spi.AuditLogStore;
import io.micronaut.context.ApplicationContext;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Wiring test against a real Micronaut context.
 *
 * <p>The unit tests construct the filters by hand, which proves the logic but not the registration: whether
 * Micronaut actually creates these beans, whether the store the filters receive is the one the application
 * sees, and whether configuration binds. This starts a real {@link ApplicationContext} and asks it.
 *
 * <p><b>What it does not cover:</b> an embedded HTTP server. Starting one needs a netty version that the
 * Spring Boot BOM and the Micronaut platform disagree about, and that is a build problem to solve separately
 * rather than a reason to leave the wiring untested. The filters are invoked directly with real Micronaut
 * request objects instead.
 *
 * @author Puneet Swarup
 */
class MicronautContextTest {

  @Test
  @DisplayName("GIVEN a real context WHEN started THEN the adapter beans are registered")
  void registersTheBeans() {
    try (ApplicationContext context =
        ApplicationContext.run(Map.of("audit.logging.service-name", "it-app"))) {
      assertThat(context.getBean(AuditLogStore.class)).isInstanceOf(InMemoryAuditLogStore.class);
      assertThat(context.getBean(AuditRecordFactory.class)).isNotNull();
      assertThat(context.getBean(AuditLogServerFilter.class)).isNotNull();
      assertThat(context.getBean(AuditLogClientFilter.class)).isNotNull();
    }
  }

  @Test
  @DisplayName("GIVEN a real context WHEN configuration binds THEN the service name is used")
  void bindsConfiguration() {
    try (ApplicationContext context =
        ApplicationContext.run(Map.of("audit.logging.service-name", "it-app"))) {
      assertThat(context.getBean(AuditLoggingConfiguration.class).getServiceName())
          .isEqualTo("it-app");
    }
  }

  @Test
  @DisplayName("GIVEN a real context WHEN a request passes the filter THEN the injected store holds it")
  void theInjectedStoreReceivesTheRecord() {
    try (ApplicationContext context =
        ApplicationContext.run(Map.of("audit.logging.service-name", "it-app"))) {
      AuditLogServerFilter filter = context.getBean(AuditLogServerFilter.class);
      InMemoryAuditLogStore store = context.getBean(InMemoryAuditLogStore.class);
      HttpRequest<?> request = HttpRequest.GET("/orders/42");

      filter.begin(request);
      filter.complete(request, HttpResponse.ok());

      assertThat(store.search(AuditLogQuery.builder().build()).getContent())
          .singleElement()
          .satisfies(
              record -> {
                assertThat(record.getServiceName()).isEqualTo("it-app");
                assertThat(record.getUrl()).isEqualTo("/orders/42");
                assertThat(record.getMethod()).isEqualTo("GET");
              });
    }
  }

  @Test
  @DisplayName("GIVEN a real context WHEN an excluded path passes THEN nothing is stored")
  void excludedPathsAreRespected() {
    try (ApplicationContext context = ApplicationContext.run(Map.of())) {
      AuditLogServerFilter filter = context.getBean(AuditLogServerFilter.class);
      InMemoryAuditLogStore store = context.getBean(InMemoryAuditLogStore.class);
      HttpRequest<?> request = HttpRequest.GET("/health");

      filter.begin(request);
      filter.complete(request, HttpResponse.ok());

      assertThat(store.size()).isZero();
    }
  }

  @Test
  @DisplayName("GIVEN auditing disabled WHEN configured THEN the filter stores nothing")
  void honoursTheEnabledFlag() {
    try (ApplicationContext context =
        ApplicationContext.run(Map.of("audit.logging.enabled", "false"))) {
      AuditLogServerFilter filter = context.getBean(AuditLogServerFilter.class);
      InMemoryAuditLogStore store = context.getBean(InMemoryAuditLogStore.class);
      HttpRequest<?> request = HttpRequest.GET("/orders/42");

      filter.begin(request);
      filter.complete(request, HttpResponse.ok());

      assertThat(store.size()).isZero();
    }
  }
}
