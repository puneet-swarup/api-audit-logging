package com.api.audit.micronaut;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.api.audit.model.AuditLogRecord;
import com.api.audit.query.AuditLogQuery;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.client.HttpClient;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import java.net.URL;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * End-to-end test: a real Micronaut application, an embedded server, a real HTTP call, and the record that
 * comes out of it.
 *
 * <p>The unit tests call the filters directly, which proves the filter logic but not the wiring — that the
 * filter is registered, that the request reaches it with the path and status the record needs, and that the
 * store bean is the one the application sees. This does.
 *
 * @author Puneet Swarup
 */
@MicronautTest
@Property(name = "audit.logging.service-name", value = "it-app")
class AuditLogIntegrationTest {

  @Inject InMemoryAuditLogStore store;

  @Inject EmbeddedServer server;

  /** Bound to the embedded server explicitly: a relative {@code @Client("/")} has no URL to resolve. */
  private HttpClient client() {
    try {
      return HttpClient.create(new URL("http://localhost:" + server.getPort()));
    } catch (java.net.MalformedURLException ex) {
      throw new IllegalStateException("cannot build the test client URL", ex);
    }
  }

  private List<AuditLogRecord> recordsFor(String path) {
    return store.search(AuditLogQuery.builder().size(100).build()).getContent().stream()
        .filter(record -> path.equals(record.getUrl()))
        .toList();
  }

  @Test
  @DisplayName("GIVEN a real request WHEN it completes THEN an audit record is stored")
  void recordsARealRequest() {
    HttpClient http = client();
    HttpResponse<String> response = http.toBlocking().exchange("/orders/42", String.class);

    assertThat(response.getStatus().getCode()).isEqualTo(200);
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () -> {
              List<AuditLogRecord> records = recordsFor("/orders/42");
              assertThat(records).hasSize(1);
              AuditLogRecord record = records.get(0);
              assertThat(record.getServiceName()).isEqualTo("it-app");
              assertThat(record.getMethod()).isEqualTo("GET");
              assertThat(record.getHttpStatus()).isEqualTo(200);
              assertThat(record.getType()).isEqualTo("INCOMING");
            });
  }

  @Test
  @DisplayName("GIVEN a request with a correlation header WHEN recorded THEN the id is carried")
  void carriesTheCorrelationId() {
    HttpClient http = client();
    http.toBlocking()
        .exchange(HttpRequest.GET("/orders/7").header("X-Correlation-Id", "corr-it"), String.class);

    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () ->
                assertThat(recordsFor("/orders/7"))
                    .anySatisfy(
                        record -> assertThat(record.getCorrelationId()).isEqualTo("corr-it")));
  }

  @Test
  @DisplayName("GIVEN an excluded path WHEN requested THEN nothing is recorded")
  void skipsExcludedPaths() {
    HttpClient http = client();
    http.toBlocking().exchange("/health", String.class);

    await()
        .atMost(Duration.ofSeconds(2))
        .untilAsserted(() -> assertThat(recordsFor("/health")).isEmpty());
  }

  /** A controller the test calls, so the filter sees a real handler. */
  @Controller("/orders")
  @Requires(classes = AuditLogIntegrationTest.class)
  static class OrdersController {

    /**
     * Returns a fixed body.
     *
     * @return the order
     */
    @Get("/42")
    String get() {
      return "{\"id\":42}";
    }

    /**
     * Returns a fixed body for the correlation test.
     *
     * @return the order
     */
    @Get("/7")
    String get7() {
      return "{\"id\":7}";
    }
  }

  /** A controller for the excluded-path check. */
  @Controller("/health")
  @Requires(classes = AuditLogIntegrationTest.class)
  static class HealthController {

    /**
     * Returns a fixed health body.
     *
     * @return the health payload
     */
    @Get
    String health() {
      return "{\"status\":\"UP\"}";
    }
  }
}
