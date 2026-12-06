package com.api.audit.storage.opensearch;

import com.api.audit.config.AuditLoggingProperties;
import com.api.audit.spi.AuditLogStore;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

/**
 * Registers the OpenSearch sink when {@code audit.logging.storage.type=opensearch}.
 *
 * @author Puneet Swarup
 */
@AutoConfiguration(afterName = "com.api.audit.config.LoggingAutoConfiguration")
@EnableConfigurationProperties(AuditLoggingProperties.class)
@ConditionalOnExpression("'${audit.logging.enabled:true}' == 'true' and '${audit.logging.storage.type:}' == 'opensearch'")
public class OpenSearchAuditLogAutoConfiguration {

  /**
   * Creates the store and, when configured, applies the index template so the record fields are mapped
   * as keywords rather than guessed by dynamic mapping.
   *
   * @param properties the library configuration
   * @return the store
   */
  @Bean
  @ConditionalOnMissingBean(AuditLogStore.class)
  public AuditLogStore openSearchAuditLogStore(AuditLoggingProperties properties) {
    AuditLoggingProperties.OpenSearch config = properties.getOpenSearch();
    RestClient client = buildClient(config);
    if (config.isApplyIndexTemplate()) {
      applyIndexTemplate(client);
    }
    return new OpenSearchAuditLogStore(
        client, config.getIndexPrefix(), config.getBatchSize(), java.time.Clock.systemUTC());
  }

  private RestClient buildClient(AuditLoggingProperties.OpenSearch config) {
    SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(config.getConnectTimeoutMillis());
    factory.setReadTimeout(config.getReadTimeoutMillis());
    RestClient.Builder builder = RestClient.builder().baseUrl(config.getUrl()).requestFactory(factory);
    if (StringUtils.hasText(config.getUsername())) {
      builder.defaultHeaders(
          headers ->
              headers.setBasicAuth(
                  config.getUsername(),
                  config.getPassword() == null ? "" : config.getPassword()));
    }
    return builder.build();
  }

  /**
   * Applies the shipped index template. A cluster that is not reachable at startup must not stop the
   * application: the sink still works with dynamic mapping, so this only warns.
   */
  private void applyIndexTemplate(RestClient client) {
    String template = resource("/opensearch/audit-index-template.json");
    if (template == null) {
      // Never PUT an empty body over a template that may already be correct in the cluster.
      org.slf4j.LoggerFactory.getLogger(OpenSearchAuditLogAutoConfiguration.class)
          .warn("[AuditLog] OpenSearch index template is missing from the classpath; skipping");
      return;
    }
    try {
      client
          .put()
          .uri("/_index_template/audit-log-template")
          .header(HttpHeaders.CONTENT_TYPE, "application/json")
          .body(template)
          .retrieve()
          .toBodilessEntity();
    } catch (RuntimeException ex) {
      org.slf4j.LoggerFactory.getLogger(OpenSearchAuditLogAutoConfiguration.class)
          .warn(
              "[AuditLog] could not apply the OpenSearch index template, continuing with dynamic mapping: {}",
              ex.getMessage());
    }
  }

  private String resource(String path) {
    try (java.io.InputStream in = getClass().getResourceAsStream(path)) {
      return in == null
          ? null
          : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    } catch (java.io.IOException ex) {
      return null;
    }
  }
}
