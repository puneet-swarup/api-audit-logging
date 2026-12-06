package com.api.audit.storage.s3;

import com.api.audit.config.AuditLoggingProperties;
import com.api.audit.spi.AuditLogStore;
import java.net.URI;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;

/**
 * Registers the S3 archival sink when {@code audit.logging.storage.type=s3}.
 *
 * @author Puneet Swarup
 */
@AutoConfiguration(afterName = "com.api.audit.config.LoggingAutoConfiguration")
@ConditionalOnClass(S3Client.class)
@EnableConfigurationProperties(AuditLoggingProperties.class)
@ConditionalOnExpression("'${audit.logging.enabled:true}' == 'true' and '${audit.logging.storage.type:}' == 's3'")
public class S3AuditLogAutoConfiguration {

  /**
   * Creates the archival store. The S3 client is created and closed with the context.
   *
   * @param properties the library configuration
   * @return the store
   */
  @Bean
  @ConditionalOnMissingBean(AuditLogStore.class)
  public AuditLogStore s3AuditLogStore(AuditLoggingProperties properties) {
    AuditLoggingProperties.S3 config = properties.getS3();
    return new S3AuditLogStore(
        buildClient(config), config.getBucket(), config.getPrefix(), config.getBatchSize(),
        java.time.Clock.systemUTC());
  }

  private S3Client buildClient(AuditLoggingProperties.S3 config) {
    S3ClientBuilder builder = S3Client.builder();
    if (StringUtils.hasText(config.getRegion())) {
      builder.region(Region.of(config.getRegion()));
    }
    if (StringUtils.hasText(config.getEndpoint())) {
      // A custom endpoint is the S3-compatible case (MinIO, LocalStack); path-style access is what
      // those servers expect.
      builder.endpointOverride(URI.create(config.getEndpoint())).forcePathStyle(true);
    }
    return builder.build();
  }
}
