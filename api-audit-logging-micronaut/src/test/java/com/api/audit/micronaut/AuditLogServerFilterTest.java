package com.api.audit.micronaut;

import static org.assertj.core.api.Assertions.assertThat;

import com.api.audit.query.AuditLogQuery;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AuditLogServerFilterTest {

  private InMemoryAuditLogStore store;
  private AuditLogServerFilter filter;

  @BeforeEach
  void setUp() {
    AuditLoggingConfiguration configuration = new AuditLoggingConfiguration();
    configuration.setServiceName("orders");
    store = new InMemoryAuditLogStore(10);
    filter = new AuditLogServerFilter(configuration, new AuditRecordFactory(configuration), store);
  }

  @Test
  @DisplayName("GIVEN a request WHEN it completes THEN one record is stored")
  void storesOneRecord() {
    HttpRequest<?> request = HttpRequest.GET("/orders/42");

    filter.begin(request);
    filter.complete(request, HttpResponse.ok());

    assertThat(store.size()).isEqualTo(1);
    assertThat(store.search(AuditLogQuery.builder().build()).getContent().get(0).getUrl())
        .isEqualTo("/orders/42");
  }

  @Test
  @DisplayName("GIVEN an excluded path WHEN it completes THEN nothing is stored")
  void skipsExcludedPaths() {
    HttpRequest<?> request = HttpRequest.GET("/health");

    filter.begin(request);
    filter.complete(request, HttpResponse.ok());

    assertThat(store.size()).isZero();
  }

  @Test
  @DisplayName("GIVEN a failing store WHEN the request completes THEN the request is not broken")
  void aFailingStoreDoesNotPropagate() {
    AuditLoggingConfiguration configuration = new AuditLoggingConfiguration();
    AuditLogServerFilter broken =
        new AuditLogServerFilter(
            configuration,
            new AuditRecordFactory(configuration),
            record -> {
              throw new IllegalStateException("store down");
            });
    HttpRequest<?> request = HttpRequest.GET("/orders");

    broken.begin(request);
    broken.complete(request, HttpResponse.ok());
  }

  @Test
  @DisplayName("GIVEN the same path twice WHEN both complete THEN two records are stored")
  void storesEveryRequest() {
    for (int i = 0; i < 2; i++) {
      HttpRequest<?> request = HttpRequest.GET("/orders");
      filter.begin(request);
      filter.complete(request, HttpResponse.ok());
    }

    assertThat(store.size()).isEqualTo(2);
  }
}
