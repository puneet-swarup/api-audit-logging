package com.api.audit.storage.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import com.api.audit.entity.ApiAuditLog;
import com.api.audit.model.AuditLogRecord;
import com.api.audit.query.AuditLogPage;
import com.api.audit.query.AuditLogQuery;
import com.api.audit.repository.ApiAuditLogRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;

/**
 * Integration tests for the default production store, run against a real database rather than a mock.
 *
 * <p>The unit tests prove the field mapping in isolation. These prove the parts that only fail
 * against a database: that a record survives a round trip, that tags are stored as usable JSON, that
 * {@code saveAll} persists every record, that the retention purge deletes only what it should, and
 * that the search store applies its filters and paging.
 *
 * @author Puneet Swarup
 */
@DataJpaTest(properties = {"spring.flyway.enabled=false"})
@Import({JpaAuditLogStore.class, JpaAuditLogSearchStore.class})
class JpaAuditLogStoreIntegrationTest {

  @Autowired private JpaAuditLogStore store;
  @Autowired private JpaAuditLogSearchStore searchStore;
  @Autowired private ApiAuditLogRepository repository;
  @Autowired private TestEntityManager entityManager;

  /**
   * Writes pending changes and detaches everything, so the assertions read from the database rather
   * than from the first-level cache. Without this a field that is never persisted would still read
   * back with the value the store set on the object, and the round-trip test would prove nothing.
   */
  private void flushAndClear() {
    entityManager.flush();
    entityManager.clear();
  }

  private AuditLogRecord record(String correlationId, String type, LocalDateTime at) {
    return AuditLogRecord.builder()
        .serviceName("orders")
        .type(type)
        .method("POST")
        .description("CREATE_ORDER")
        .url("/orders")
        .queryString("source=test")
        .requestHeaders("{\"User-Agent\":[\"JUnit\"]}")
        .responseHeaders("{\"Content-Type\":[\"application/json\"]}")
        .requestBody("{\"id\":1}")
        .responseBody("{\"ok\":true}")
        .httpStatus(201)
        .duration(17)
        .correlationId(correlationId)
        .traceId("4bf92f3577b34da6a3ce929d0e0e4736")
        .spanId("00f067aa0ba902b7")
        .parentSpanId("1111111122222222")
        .actor("alice")
        .action("POST")
        .resource("/orders")
        .outcome(com.api.audit.model.AuditOutcome.SUCCESS)
        .clientIp("203.0.113.10")
        .userAgent("JUnit")
        .principalName("alice")
        .errorType("None")
        .errorMessage("")
        .tags(Map.of("env", "test"))
        .timestamp(at)
        .build();
  }

  @Test
  @DisplayName("GIVEN a fully populated record WHEN saved THEN every field survives the round trip")
  void recordSurvivesTheRoundTrip() {
    LocalDateTime at = LocalDateTime.of(2026, 5, 25, 4, 30);
    store.save(record("corr-1", "INCOMING", at));
    flushAndClear();

    List<ApiAuditLog> rows = repository.findAll();
    assertThat(rows).hasSize(1);
    ApiAuditLog row = rows.get(0);
    assertThat(row.getServiceName()).isEqualTo("orders");
    assertThat(row.getType()).isEqualTo("INCOMING");
    assertThat(row.getMethod()).isEqualTo("POST");
    assertThat(row.getDescription()).isEqualTo("CREATE_ORDER");
    assertThat(row.getUrl()).isEqualTo("/orders");
    assertThat(row.getQueryString()).isEqualTo("source=test");
    assertThat(row.getRequestHeaders()).isEqualTo("{\"User-Agent\":[\"JUnit\"]}");
    assertThat(row.getResponseHeaders()).isEqualTo("{\"Content-Type\":[\"application/json\"]}");
    assertThat(row.getRequestBody()).isEqualTo("{\"id\":1}");
    assertThat(row.getResponseBody()).isEqualTo("{\"ok\":true}");
    assertThat(row.getHttpStatus()).isEqualTo(201);
    assertThat(row.getDuration()).isEqualTo(17);
    assertThat(row.getCorrelationId()).isEqualTo("corr-1");
    assertThat(row.getClientIp()).isEqualTo("203.0.113.10");
    assertThat(row.getPrincipalName()).isEqualTo("alice");
    assertThat(row.getTraceId()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
    assertThat(row.getSpanId()).isEqualTo("00f067aa0ba902b7");
    assertThat(row.getParentSpanId()).isEqualTo("1111111122222222");
    assertThat(row.getActor()).isEqualTo("alice");
    assertThat(row.getAction()).isEqualTo("POST");
    assertThat(row.getResource()).isEqualTo("/orders");
    assertThat(row.getOutcome()).isEqualTo("SUCCESS");
    assertThat(row.getUserAgent()).isEqualTo("JUnit");
    assertThat(row.getErrorType()).isEqualTo("None");
    assertThat(row.getErrorMessage()).isEmpty();
    assertThat(row.getTimestamp()).isEqualTo(at);
    assertThat(row.getTags()).isEqualTo("{\"env\":\"test\"}");
  }

  @Test
  @DisplayName("GIVEN tags with quotes and backslashes WHEN saved THEN the JSON stays parseable")
  void tagsAreEscaped() {
    AuditLogRecord record =
        record("corr-tags", "INCOMING", LocalDateTime.now()).toBuilder()
            .tags(Map.of("note", "say \"hi\"\\ok"))
            .build();

    store.save(record);
    flushAndClear();

    assertThat(repository.findAll().get(0).getTags()).isEqualTo("{\"note\":\"say \\\"hi\\\"\\\\ok\"}");
  }

  @Test
  @DisplayName("GIVEN no tags WHEN saved THEN the column is null rather than an empty object")
  void emptyTagsBecomeNull() {
    store.save(record("corr-none", "INCOMING", LocalDateTime.now()).toBuilder().tags(Map.of()).build());
    flushAndClear();

    assertThat(repository.findAll().get(0).getTags()).isNull();
  }

  @Test
  @DisplayName("GIVEN a group of records WHEN saveAll is called THEN all of them are persisted")
  void saveAllPersistsTheGroup() {
    store.saveAll(
        List.of(
            record("corr-a", "INCOMING", LocalDateTime.now()),
            record("corr-b", "INCOMING", LocalDateTime.now()),
            record("corr-c", "OUTGOING", LocalDateTime.now())));
    flushAndClear();

    assertThat(repository.count()).isEqualTo(3);
  }

  @Test
  @DisplayName("GIVEN an empty group WHEN saveAll is called THEN nothing happens")
  void saveAllIgnoresAnEmptyGroup() {
    store.saveAll(List.of());
    flushAndClear();

    assertThat(repository.count()).isZero();
  }

  @Test
  @DisplayName("GIVEN records either side of a cutoff WHEN purging THEN only the old ones go")
  void purgeDeletesOnlyRecordsBeforeTheCutoff() {
    LocalDateTime cutoff = LocalDateTime.of(2026, 5, 25, 12, 0);
    store.save(record("old-1", "INCOMING", cutoff.minusDays(2)));
    store.save(record("old-2", "INCOMING", cutoff.minusHours(1)));
    store.save(record("new-1", "INCOMING", cutoff.plusHours(1)));
    store.save(record("new-2", "INCOMING", cutoff.plusDays(1)));

    long purged = store.purgeBefore(cutoff);
    flushAndClear();

    assertThat(purged).isEqualTo(2);
    assertThat(repository.findAll())
        .extracting(ApiAuditLog::getCorrelationId)
        .containsExactlyInAnyOrder("new-1", "new-2");
  }

  @Test
  @DisplayName("GIVEN nothing to purge WHEN purging THEN zero is returned")
  void purgeWithNothingToDelete() {
    store.save(record("keep", "INCOMING", LocalDateTime.now()));
    flushAndClear();

    assertThat(store.purgeBefore(LocalDateTime.now().minusDays(30))).isZero();
    flushAndClear();
    // Nothing may be deleted: the return value alone would pass an implementation that deletes
    // everything and reports zero.
    assertThat(repository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName("GIVEN stored records WHEN searching by correlation id THEN only the match returns")
  void searchFiltersByCorrelationId() {
    store.save(record("corr-x", "INCOMING", LocalDateTime.now()));
    store.save(record("corr-y", "INCOMING", LocalDateTime.now()));

    AuditLogPage<AuditLogRecord> page =
        searchStore.search(AuditLogQuery.builder().correlationId("corr-x").build());

    assertThat(page.getContent()).hasSize(1);
    assertThat(page.getContent().get(0).getCorrelationId()).isEqualTo("corr-x");
    assertThat(page.getContent().get(0).getTags()).containsEntry("env", "test");
  }

  @Test
  @DisplayName("GIVEN stored records WHEN searching by type and window THEN the filters compose")
  void searchFiltersByTypeAndWindow() {
    LocalDateTime base = LocalDateTime.of(2026, 5, 25, 12, 0);
    store.save(record("in-window", "INCOMING", base));
    store.save(record("out-window", "INCOMING", base.minusDays(3)));
    store.save(record("wrong-type", "OUTGOING", base));

    AuditLogPage<AuditLogRecord> page =
        searchStore.search(
            AuditLogQuery.builder()
                .type("INCOMING")
                .start(base.minusHours(1))
                .end(base.plusHours(1))
                .build());

    assertThat(page.getContent())
        .extracting(AuditLogRecord::getCorrelationId)
        .containsExactly("in-window");
  }

  @Test
  @DisplayName("GIVEN more records than a page WHEN paging THEN the page size and total are right")
  void searchPages() {
    for (int i = 0; i < 5; i++) {
      store.save(record("corr-" + i, "INCOMING", LocalDateTime.now().plusSeconds(i)));
    }

    AuditLogPage<AuditLogRecord> firstPage =
        searchStore.search(AuditLogQuery.builder().size(2).page(0).sortAscending(true).build());
    AuditLogPage<AuditLogRecord> secondPage =
        searchStore.search(AuditLogQuery.builder().size(2).page(1).sortAscending(true).build());

    assertThat(firstPage.getContent()).hasSize(2);
    assertThat(firstPage.getTotalElements()).isEqualTo(5);
    assertThat(secondPage.getContent()).hasSize(2);
    // The two pages must be different records, which fails if the page parameter is ignored.
    assertThat(secondPage.getContent())
        .extracting(AuditLogRecord::getCorrelationId)
        .doesNotContainAnyElementsOf(
            firstPage.getContent().stream().map(AuditLogRecord::getCorrelationId).toList());
  }
}
