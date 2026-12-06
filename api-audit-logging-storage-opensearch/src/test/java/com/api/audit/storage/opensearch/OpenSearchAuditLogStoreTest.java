package com.api.audit.storage.opensearch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.api.audit.model.AuditLogRecord;
import com.api.audit.model.AuditOutcome;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

/**
 * Exercises the sink against a real HTTP server: the JDK's own, so the assertions are about the request
 * the cluster would actually receive rather than about a mock.
 *
 * @author Puneet Swarup
 */
class OpenSearchAuditLogStoreTest {

  private HttpServer server;
  private final List<String> bodies = new CopyOnWriteArrayList<>();
  private final List<String> paths = new CopyOnWriteArrayList<>();
  private volatile int status = 200;
  private RestClient client;

  @BeforeEach
  void startServer() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          paths.add(exchange.getRequestURI().getPath());
          bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          byte[] response = "{\"errors\":false}".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(status, response.length);
          exchange.getResponseBody().write(response);
          exchange.close();
        });
    server.start();
    client =
        RestClient.builder()
            .baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
            .build();
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  private AuditLogRecord record(String correlationId) {
    return AuditLogRecord.builder()
        .serviceName("orders")
        .type("INCOMING")
        .actor("alice")
        .action("GET")
        .resource("/orders/42")
        .outcome(AuditOutcome.SUCCESS)
        .correlationId(correlationId)
        .httpStatus(200)
        .timestamp(LocalDateTime.of(2026, 12, 6, 10, 0))
        .build();
  }

  private OpenSearchAuditLogStore store(int batchSize) {
    return new OpenSearchAuditLogStore(
        client, "audit", batchSize, Clock.fixed(Instant.parse("2026-12-06T10:00:00Z"), ZoneOffset.UTC));
  }

  @Test
  @DisplayName("GIVEN a record WHEN the batch fills THEN one bulk request carries it")
  void flushesABulkRequest() {
    OpenSearchAuditLogStore store = store(2);

    store.save(record("corr-1"));
    assertThat(bodies).isEmpty();

    store.save(record("corr-2"));

    assertThat(bodies).hasSize(1);
    assertThat(paths.get(0)).isEqualTo("/audit-2026.12.06/_bulk");
    assertThat(bodies.get(0)).contains("\"index\":{}").contains("corr-1").contains("corr-2");
    // NDJSON: one action line and one document line per record.
    assertThat(bodies.get(0).lines().count()).isEqualTo(4);
  }

  @Test
  @DisplayName("GIVEN buffered records WHEN flushed explicitly THEN they are sent")
  void explicitFlushSendsTheBuffer() {
    OpenSearchAuditLogStore store = store(100);
    store.save(record("corr-3"));
    assertThat(store.buffered()).isEqualTo(1);

    store.flush();

    assertThat(store.buffered()).isZero();
    assertThat(bodies.get(0)).contains("corr-3");
  }

  @Test
  @DisplayName("GIVEN nothing buffered WHEN flushed THEN no request is made")
  void emptyFlushIsANoOp() {
    store(10).flush();

    assertThat(bodies).isEmpty();
  }

  @Test
  @DisplayName("GIVEN a batch WHEN saveAll is used THEN all records go in one request")
  void saveAllSendsOneRequest() {
    OpenSearchAuditLogStore store = store(10);

    store.saveAll(List.of(record("a"), record("b"), record("c")));
    store.flush();

    assertThat(bodies).hasSize(1);
    assertThat(bodies.get(0)).contains("\"correlationId\":\"a\"")
        .contains("\"correlationId\":\"b\"")
        .contains("\"correlationId\":\"c\"");
  }

  @Test
  @DisplayName("GIVEN the cluster rejects the batch WHEN flushing THEN the failure is reported")
  void failedFlushIsReported() {
    status = 503;
    OpenSearchAuditLogStore store = store(1);

    assertThatThrownBy(() -> store.save(record("corr-4")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("OpenSearch bulk index failed");
  }

  @Test
  @DisplayName("GIVEN the record fields WHEN serialized THEN the normalized fields are in the body")
  void bodyCarriesNormalizedFields() {
    OpenSearchAuditLogStore store = store(1);

    store.save(record("corr-5"));

    assertThat(bodies.get(0))
        .contains("\"actor\":\"alice\"")
        .contains("\"action\":\"GET\"")
        .contains("\"resource\":\"/orders/42\"")
        .contains("\"outcome\":\"SUCCESS\"");
  }

  @Test
  @DisplayName("GIVEN the daily index WHEN named THEN the prefix and UTC date are used")
  void indexNameUsesTheDate() {
    assertThat(store(10).indexName()).isEqualTo("audit-2026.12.06");
  }
}
