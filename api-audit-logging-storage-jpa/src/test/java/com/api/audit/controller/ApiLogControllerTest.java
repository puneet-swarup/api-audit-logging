package com.api.audit.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.api.audit.query.AuditLogPage;
import com.api.audit.query.AuditLogQuery;
import com.api.audit.spi.AuditLogSearchStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import com.api.audit.config.AuditLoggingProperties;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.Mock;
import org.springframework.context.ApplicationEventPublisher;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Unit tests for {@link ApiLogController}.
 *
 * <p>Verifies that the controller translates HTTP pagination into the framework-neutral {@link
 * AuditLogQuery} and returns a 200 with the store result.
 *
 * @author Puneet Swarup
 */
@ExtendWith(MockitoExtension.class)
class ApiLogControllerTest {

  @Mock private AuditLogSearchStore searchStore;
  @Mock private ApplicationEventPublisher publisher;

  private AuditLoggingProperties properties;
  private ApiLogController controller;

  @BeforeEach
  void setUp() {
    properties = new AuditLoggingProperties();
    properties.getInternal().setMaxPageSize(200);
    controller = new ApiLogController(searchStore, properties, publisher);
  }

  @Test
  @DisplayName("GIVEN GET request WHEN getLogs called THEN return 200 OK with the store result")
  void testGetLogs() {
    when(searchStore.search(any(AuditLogQuery.class))).thenReturn(AuditLogPage.empty(0, 20));

    ResponseEntity<AuditLogPage<com.api.audit.model.AuditLogRecord>> response =
        controller.getLogs(
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            Pageable.unpaged(),
            new org.springframework.mock.web.MockHttpServletRequest("GET", "/internal/audit-logs"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    verify(searchStore, times(1)).search(any(AuditLogQuery.class));
  }

  @Test
  @DisplayName("GIVEN filter params WHEN getLogs called THEN they are mapped into the query")
  void filtersAreMappedIntoQuery() {
    when(searchStore.search(any(AuditLogQuery.class))).thenReturn(AuditLogPage.empty(0, 20));

    controller.getLogs(
        "corr-1",
        null,
        null,
        "INCOMING",
        "/api",
        "svc",
        "GET",
        200,
        "10.0.0.1",
        "puneet",
        "HTTP_500",
        "module",
        "payments",
        Pageable.unpaged(),
        new org.springframework.mock.web.MockHttpServletRequest("GET", "/internal/audit-logs"));

    ArgumentCaptor<AuditLogQuery> captor = ArgumentCaptor.forClass(AuditLogQuery.class);
    verify(searchStore).search(captor.capture());
    AuditLogQuery query = captor.getValue();
    assertThat(query.getCorrelationId()).isEqualTo("corr-1");
    assertThat(query.getType()).isEqualTo("INCOMING");
    assertThat(query.getTagKey()).isEqualTo("module");
    assertThat(query.getTagValue()).isEqualTo("payments");
    assertThat(query.getHttpStatus()).isEqualTo(200);
  }

  @Test
  @DisplayName("GIVEN a page size above the cap WHEN queried THEN the query is clamped to the cap")
  void pageSizeIsCapped() {
    when(searchStore.search(any(AuditLogQuery.class))).thenReturn(AuditLogPage.empty(0, 200));
    ArgumentCaptor<AuditLogQuery> captor = ArgumentCaptor.forClass(AuditLogQuery.class);

    controller.getLogs(
        null, null, null, null, null, null, null, null, null, null, null, null, null,
        org.springframework.data.domain.PageRequest.of(0, 10_000),
        new org.springframework.mock.web.MockHttpServletRequest("GET", "/internal/audit-logs"));

    verify(searchStore).search(captor.capture());
    assertThat(captor.getValue().getSize()).isEqualTo(200);
  }

  @Test
  @DisplayName("GIVEN a successful read WHEN served THEN an AUDIT_ACCESS record is published")
  void readingTheAuditTrailIsAudited() {
    when(searchStore.search(any(AuditLogQuery.class))).thenReturn(AuditLogPage.empty(0, 20));
    ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);

    controller.getLogs(
        null, null, null, null, null, null, null, null, null, null, null, null, null,
        org.springframework.data.domain.PageRequest.of(0, 20),
        new org.springframework.mock.web.MockHttpServletRequest("GET", "/internal/audit-logs"));

    verify(publisher).publishEvent(captor.capture());
    com.api.audit.event.ApiLogEvent event = (com.api.audit.event.ApiLogEvent) captor.getValue();
    assertThat(event.record().getType()).isEqualTo("AUDIT_ACCESS");
    assertThat(event.record().getUrl()).isEqualTo("/internal/audit-logs");
    assertThat(event.record().getTags()).containsKey("total");
  }

  @Test
  @DisplayName("GIVEN audit-access disabled WHEN served THEN nothing is published")
  void accessAuditCanBeDisabled() {
    properties.getInternal().setAuditAccess(false);
    when(searchStore.search(any(AuditLogQuery.class))).thenReturn(AuditLogPage.empty(0, 20));

    controller.getLogs(
        null, null, null, null, null, null, null, null, null, null, null, null, null,
        org.springframework.data.domain.PageRequest.of(0, 20),
        new org.springframework.mock.web.MockHttpServletRequest("GET", "/internal/audit-logs"));

    verify(publisher, times(0)).publishEvent(any());
  }
}
