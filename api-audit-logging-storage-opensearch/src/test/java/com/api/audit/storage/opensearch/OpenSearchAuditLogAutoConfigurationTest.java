package com.api.audit.storage.opensearch;

import static org.assertj.core.api.Assertions.assertThat;

import com.api.audit.config.AuditLoggingProperties;
import com.api.audit.spi.AuditLogStore;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class OpenSearchAuditLogAutoConfigurationTest {

  private HttpServer server;
  private final List<String> paths = new CopyOnWriteArrayList<>();
  private final List<String> authorization = new CopyOnWriteArrayList<>();
  private final List<String> templates = new CopyOnWriteArrayList<>();
  private volatile int templateStatus = 200;

  @BeforeEach
  void startServer() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          String path = exchange.getRequestURI().getPath();
          paths.add(path);
          String auth = exchange.getRequestHeaders().getFirst("Authorization");
          authorization.add(auth == null ? "" : auth);
          String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
          if (path.startsWith("/_index_template")) {
            templates.add(body);
          }
          int status = path.startsWith("/_index_template") ? templateStatus : 200;
          byte[] response = "{\"acknowledged\":true,\"errors\":false}".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(status, response.length);
          exchange.getResponseBody().write(response);
          exchange.close();
        });
    server.start();
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  private String url() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  private ApplicationContextRunner runner() {
    return new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(OpenSearchAuditLogAutoConfiguration.class));
  }

  @Test
  @DisplayName("GIVEN the opensearch storage type WHEN the context starts THEN the store is registered")
  void registersTheStore() {
    runner()
        .withPropertyValues(
            "audit.logging.storage.type=opensearch", "audit.logging.opensearch.url=" + url())
        .run(
            context -> {
              assertThat(context).hasSingleBean(AuditLogStore.class);
              assertThat(context.getBean(AuditLogStore.class))
                  .isInstanceOf(OpenSearchAuditLogStore.class);
            });
  }

  @Test
  @DisplayName("GIVEN another storage type WHEN the context starts THEN no OpenSearch store appears")
  void backsOffForOtherStores() {
    runner()
        .withPropertyValues("audit.logging.storage.type=memory")
        .run(context -> assertThat(context).doesNotHaveBean(AuditLogStore.class));
  }

  @Test
  @DisplayName("GIVEN the library disabled WHEN the context starts THEN no store appears")
  void backsOffWhenDisabled() {
    runner()
        .withPropertyValues(
            "audit.logging.enabled=false",
            "audit.logging.storage.type=opensearch",
            "audit.logging.opensearch.url=" + url())
        .run(context -> assertThat(context).doesNotHaveBean(AuditLogStore.class));
  }

  @Test
  @DisplayName("GIVEN the default configuration WHEN the context starts THEN the index template is applied")
  void appliesTheIndexTemplate() {
    runner()
        .withPropertyValues(
            "audit.logging.storage.type=opensearch", "audit.logging.opensearch.url=" + url())
        .run(
            context -> {
              assertThat(paths).contains("/_index_template/audit-log-template");
              assertThat(templates).hasSize(1);
              assertThat(templates.get(0)).contains("audit-*").contains("\"outcome\"");
            });
  }

  @Test
  @DisplayName("GIVEN the template disabled WHEN the context starts THEN nothing is sent")
  void indexTemplateCanBeDisabled() {
    runner()
        .withPropertyValues(
            "audit.logging.storage.type=opensearch",
            "audit.logging.opensearch.url=" + url(),
            "audit.logging.opensearch.apply-index-template=false")
        .run(context -> assertThat(templates).isEmpty());
  }

  @Test
  @DisplayName("GIVEN the cluster rejects the template WHEN the context starts THEN startup still succeeds")
  void templateFailureDoesNotBreakStartup() {
    templateStatus = 500;

    runner()
        .withPropertyValues(
            "audit.logging.storage.type=opensearch", "audit.logging.opensearch.url=" + url())
        .run(context -> assertThat(context).hasSingleBean(AuditLogStore.class));
  }

  @Test
  @DisplayName("GIVEN credentials WHEN the context starts THEN basic auth is sent")
  void sendsBasicAuth() {
    runner()
        .withPropertyValues(
            "audit.logging.storage.type=opensearch",
            "audit.logging.opensearch.url=" + url(),
            "audit.logging.opensearch.username=audit",
            "audit.logging.opensearch.password=secret")
        .run(context -> assertThat(authorization).anyMatch(value -> value.startsWith("Basic ")));
  }

  @Test
  @DisplayName("GIVEN no credentials WHEN the context starts THEN no auth header is sent")
  void noAuthWithoutCredentials() {
    runner()
        .withPropertyValues(
            "audit.logging.storage.type=opensearch", "audit.logging.opensearch.url=" + url())
        .run(context -> assertThat(authorization).allMatch(String::isEmpty));
  }

  @Test
  @DisplayName("GIVEN a host-defined store WHEN the context starts THEN the host bean wins")
  void hostStoreIsNotReplaced() {
    AuditLogStore hostStore = record -> {};

    runner()
        .withBean("hostStore", AuditLogStore.class, () -> hostStore)
        .withPropertyValues(
            "audit.logging.storage.type=opensearch", "audit.logging.opensearch.url=" + url())
        .run(context -> assertThat(context.getBean(AuditLogStore.class)).isSameAs(hostStore));
  }

  @Test
  @DisplayName("GIVEN the module WHEN properties are bound THEN the defaults are the documented ones")
  void propertyDefaults() {
    AuditLoggingProperties.OpenSearch config = new AuditLoggingProperties().getOpenSearch();

    assertThat(config.getUrl()).isEqualTo("http://localhost:9200");
    assertThat(config.getIndexPrefix()).isEqualTo("audit");
    assertThat(config.getBatchSize()).isEqualTo(200);
    assertThat(config.isApplyIndexTemplate()).isTrue();
  }
}
