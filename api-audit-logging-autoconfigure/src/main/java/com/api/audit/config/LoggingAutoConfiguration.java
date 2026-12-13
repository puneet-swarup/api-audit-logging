package com.api.audit.config;

import com.api.audit.controller.ApiLogController;
import com.api.audit.filter.AuditLogSecurityFilter;
import com.api.audit.filter.IncomingLoggingFilter;
import com.api.audit.interceptor.AuditLogInterceptor;
import com.api.audit.listener.ApiLogListener;
import com.api.audit.mask.JsonTreePayloadMasker;
import com.api.audit.mask.PayloadMasker;
import com.api.audit.policy.AnnotationAuditPolicy;
import com.api.audit.policy.AuditDecisionEngine;
import com.api.audit.policy.AuditPolicy;
import com.api.audit.policy.PathAuditPolicy;
import com.api.audit.policy.SamplingStrategy;
import com.api.audit.spi.AuditLogSearchStore;
import com.api.audit.spi.AuditLogStore;
import com.api.audit.spi.AuditMetrics;
import com.api.audit.util.JsonMasker;
import jakarta.annotation.PostConstruct;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.Ordered;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.servlet.handler.MappedInterceptor;

/**
 * Main auto-configuration class for the API Audit and Logging Library.
 *
 * <p>This configuration activates a comprehensive auditing suite, including:
 *
 * <ul>
 *   <li>Inbound HTTP request/response logging via {@link IncomingLoggingFilter}.
 *   <li>Persistence-layer auditing via {@link AuditLogInterceptor}.
 *   <li>Asynchronous execution for logging tasks to prevent latency in the primary request path.
 *   <li>Correlation ID propagation across distributed boundaries.
 * </ul>
 *
 * <p>Client-specific integrations such as Feign, RestTemplate, and WebClient are configured by
 * their own modules. That keeps the common starter small and allows services to opt into only the
 * HTTP clients they actually use.
 *
 * <p>Activation is controlled by the property {@code audit.logging.enabled}, which defaults to
 * {@code true}.
 *
 * @author Puneet Swarup
 */
@AutoConfiguration(
    afterName = {
      "com.api.audit.config.LoggingJpaConfig",
      "com.api.audit.storage.jdbc.JdbcAuditLogAutoConfiguration",
      "com.api.audit.storage.memory.MemoryAuditLogAutoConfiguration",
      "com.api.audit.storage.kafka.KafkaAuditLogAutoConfiguration"
    })
@EnableAsync
@EnableScheduling
@EnableConfigurationProperties(AuditLoggingProperties.class)
@ConditionalOnProperty(
    prefix = "audit.logging",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
public class LoggingAutoConfiguration {

  @Value("${spring.application.name:unknown-service}")
  private String appName;

  private final AuditLoggingProperties properties;

  /** Prints the library banner on startup. */
  @PostConstruct
  public void printAuditBanner() {
    log.info("[AuditLog] Audit Logging Module ready for serviceName={}", appName);
    if ("unknown-service".equals(appName)) {
      log.warn("[AuditLog] spring.application.name is not set in the host service.");
    }
  }

  /** Registers the {@link AuditLogInterceptor} for all incoming web requests. */
  @Bean
  public MappedInterceptor auditInterceptors(AuditLogInterceptor interceptor) {
    return new MappedInterceptor(new String[] {"/**"}, interceptor);
  }

  /**
   * Defines the thread pool dedicated to asynchronous logging operations.
   *
   * <p>The rejection policy when the queue is full is configurable via {@code
   * audit.logging.async.rejection-policy}:
   *
   * <ul>
   *   <li>{@code CALLER_RUNS} — no record lost; caller thread pays latency cost (default)
   *   <li>{@code DISCARD_OLDEST} — oldest queued record dropped; zero caller latency
   *   <li>{@code DISCARD} — incoming record dropped; zero caller latency
   *   <li>{@code ABORT} — throws RejectedExecutionException
   * </ul>
   *
   * <p>All policies emit a WARN log on saturation to aid capacity tuning.
   */
  @Bean(name = "logExecutor")
  public Executor logExecutor(AuditMetrics auditMetrics) {
    AuditLoggingProperties.Async asyncProps = properties.getAsync();

    ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
    executor.setCorePoolSize(asyncProps.getCorePoolSize());
    executor.setMaxPoolSize(asyncProps.getMaxPoolSize());
    executor.setQueueCapacity(asyncProps.getQueueCapacity());
    executor.setThreadNamePrefix("AuditLog-");
    executor.setRejectedExecutionHandler(
        buildRejectionHandler(asyncProps.getRejectionPolicy(), auditMetrics));
    executor.initialize();

    log.info(
        "[AuditLog] Executor ready — corePool={}, maxPool={}, queue={}, policy={}",
        asyncProps.getCorePoolSize(),
        asyncProps.getMaxPoolSize(),
        asyncProps.getQueueCapacity(),
        asyncProps.getRejectionPolicy());

    return executor;
  }

  /**
   * Builds the {@link RejectedExecutionHandler} for the configured policy.
   *
   * <p>Every policy variant emits a WARN log when triggered so saturation is always observable
   * regardless of which policy the developer chose.
   */
  private RejectedExecutionHandler buildRejectionHandler(
      AuditRejectionPolicy policy, AuditMetrics auditMetrics) {
    return switch (policy) {
      case CALLER_RUNS ->
          new ThreadPoolExecutor.CallerRunsPolicy() {
            @Override
            public void rejectedExecution(Runnable r, ThreadPoolExecutor e) {
              log.warn(
                  "[AuditLog] Queue full (CALLER_RUNS) — caller thread will persist this record."
                      + " Consider increasing audit.logging.async.queue-capacity.");
              super.rejectedExecution(r, e);
            }
          };

      case DISCARD_OLDEST ->
          new ThreadPoolExecutor.DiscardOldestPolicy() {
            // Records a drop metric before discarding the oldest queued task.
            @Override
            public void rejectedExecution(Runnable r, ThreadPoolExecutor e) {
              log.warn(
                  "[AuditLog] Queue full (DISCARD_OLDEST) — oldest pending audit record dropped."
                      + " Consider increasing audit.logging.async.queue-capacity.");
              auditMetrics.recordDropped("QUEUE_FULL", null);
              super.rejectedExecution(r, e);
            }
          };

      case DISCARD ->
          new ThreadPoolExecutor.DiscardPolicy() {
            @Override
            public void rejectedExecution(Runnable r, ThreadPoolExecutor e) {
              log.warn(
                  "[AuditLog] Queue full (DISCARD) — incoming audit record dropped."
                      + " Consider increasing audit.logging.async.queue-capacity.");
              auditMetrics.recordDropped("QUEUE_FULL", null);
              super.rejectedExecution(r, e);
            }
          };

      case ABORT ->
          new ThreadPoolExecutor.AbortPolicy() {
            @Override
            public void rejectedExecution(Runnable r, ThreadPoolExecutor e) {
              log.warn("[AuditLog] Queue full (ABORT) — throwing RejectedExecutionException.");
              super.rejectedExecution(r, e);
            }
          };
    };
  }

  /**
   * Registers the annotation-based policy. Enabled by default for backward compatibility with
   * applications that annotate their controllers with {@code @AuditLog}.
   */
  @Bean
  @ConditionalOnMissingBean(AnnotationAuditPolicy.class)
  public AnnotationAuditPolicy annotationAuditPolicy() {
    return new AnnotationAuditPolicy(properties.getPolicies().getAnnotation().isEnabled());
  }

  /**
   * Registers the path-based policy. This is the zero-code-change mode: when enabled via {@code
   * audit.logging.policies.path-based.enabled=true}, requests matching the configured rules are
   * audited without any annotation or application code change.
   */
  @Bean
  @ConditionalOnMissingBean(PathAuditPolicy.class)
  public PathAuditPolicy pathAuditPolicy() {
    return new PathAuditPolicy(properties);
  }

  /**
   * Registers the decision engine that combines all {@link AuditPolicy} beans (built-in and custom)
   * into a single decision per request.
   */
  @Bean
  @ConditionalOnMissingBean(AuditDecisionEngine.class)
  public AuditDecisionEngine auditDecisionEngine(List<AuditPolicy> policies) {
    return new AuditDecisionEngine(policies);
  }

  /** Configures the filter responsible for intercepting and logging raw inbound HTTP traffic. */
  @Bean
  public IncomingLoggingFilter incomingLoggingFilter(
      ApplicationEventPublisher publisher,
      AuditDecisionEngine decisionEngine,
      SamplingStrategy samplingStrategy,
      AuditMetrics auditMetrics) {
    return new IncomingLoggingFilter(
        publisher, appName, properties, decisionEngine, samplingStrategy, auditMetrics);
  }

  /**
   * Registers the sampling strategy. Sampling is disabled by default, so this bean has no effect
   * unless {@code audit.logging.sampling.enabled=true}.
   */
  @Bean
  @ConditionalOnMissingBean
  public SamplingStrategy samplingStrategy() {
    AuditLoggingProperties.Sampling sampling = properties.getSampling();
    return new SamplingStrategy(
        sampling.isEnabled(), sampling.getSampleRate(), sampling.isAlwaysCaptureErrors());
  }

  /** Registers the {@link IncomingLoggingFilter} with highest precedence in the filter chain. */
  @Bean
  public FilterRegistrationBean<IncomingLoggingFilter> loggingFilterRegistration(
      IncomingLoggingFilter filter) {
    FilterRegistrationBean<IncomingLoggingFilter> bean = new FilterRegistrationBean<>(filter);
    bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
    return bean;
  }

  /**
   * Registers the {@link AuditLogSecurityFilter} to protect the internal audit endpoint.
   *
   * <p>This filter runs at a higher precedence than the main logging filter to ensure
   * unauthenticated requests are rejected before any request processing occurs.
   */
  @Bean
  public FilterRegistrationBean<AuditLogSecurityFilter> auditSecurityFilterRegistration() {
    AuditLogSecurityFilter filter = new AuditLogSecurityFilter(properties, internalRateLimiter());
    FilterRegistrationBean<AuditLogSecurityFilter> registration =
        new FilterRegistrationBean<>(filter);
    registration.addUrlPatterns("/internal/audit-logs*");
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
    return registration;
  }

  /**
   * Registers the storage-agnostic retention scheduler. Active only when {@code
   * audit.logging.cleanup.enabled=true}. It invokes every {@link
   * com.api.audit.spi.AuditRetentionPolicy} bean on the configured cron.
   */
  @Bean
  @ConditionalOnProperty(prefix = "audit.logging.cleanup", name = "enabled", havingValue = "true")
  public AuditRetentionScheduler auditRetentionScheduler(
      List<com.api.audit.spi.AuditRetentionPolicy> policies) {
    return new AuditRetentionScheduler(policies, properties);
  }

  /**
   * Wraps the configured store in a hash chain so every written record links to the one before it.
   *
   * <p>Registered as {@code @Primary} with a distinct bean name: the wrapped store keeps its own name and
   * type, so the search and retention interfaces the application may inject stay available.
   *
   * @param store the store to wrap
   * @return the chaining decorator
   */
  @Bean
  @Primary
  @ConditionalOnProperty(
      prefix = "audit.logging",
      name = "hash-chain",
      havingValue = "true",
      matchIfMissing = true)
  @ConditionalOnMissingBean(name = "chainedAuditLogStore")
  @ConditionalOnBean(AuditLogStore.class)
  public com.api.audit.store.ChainedAuditLogStore chainedAuditLogStore(AuditLogStore store) {
    return new com.api.audit.store.ChainedAuditLogStore(store);
  }

  /**
   * Starts the timer that flushes buffered sinks, when the configured store is one of them.
   *
   * @param flushables every sink that buffers
   * @return the flusher, closed with the context
   */
  @Bean(destroyMethod = "close")
  @ConditionalOnProperty(
      prefix = "audit.logging.flush",
      name = "enabled",
      havingValue = "true",
      matchIfMissing = true)
  public com.api.audit.flush.AuditSinkFlusher auditSinkFlusher(
      java.util.List<com.api.audit.spi.AuditFlushable> flushables) {
    return new com.api.audit.flush.AuditSinkFlusher(
        flushables, properties.getFlush().getInterval().toMillis());
  }

  /** Registers the internal audit log controller. */
  @Bean
  @ConditionalOnBean(AuditLogSearchStore.class)
  public ApiLogController apiLogController(
      AuditLogSearchStore searchStore, ApplicationEventPublisher publisher) {
    return new ApiLogController(searchStore, properties, publisher);
  }

  /**
   * Builds the rate limiter for the internal endpoint, or {@code null} when it is disabled.
   *
   * @return the limiter, or {@code null}
   */
  private com.api.audit.filter.InternalEndpointRateLimiter internalRateLimiter() {
    com.api.audit.config.AuditLoggingProperties.Internal.RateLimit limit =
        properties.getInternal().getRateLimit();
    if (limit == null || !limit.isEnabled()) {
      return null;
    }
    return new com.api.audit.filter.InternalEndpointRateLimiter(
        limit.getRequests(), limit.getWindow().toMillis(), limit.getMaxTrackedCallers());
  }

  @Bean
  @ConditionalOnMissingBean(PayloadMasker.class)
  public PayloadMasker payloadMasker() {
    return new JsonTreePayloadMasker(properties);
  }

  @Bean
  @ConditionalOnMissingBean
  public JsonMasker jsonMasker(PayloadMasker payloadMasker) {
    return new JsonMasker(payloadMasker);
  }

  @Bean
  @ConditionalOnMissingBean
  public AuditLogInterceptor auditLogInterceptor(ApplicationEventPublisher publisher) {
    return new AuditLogInterceptor(publisher);
  }

  @Bean
  @ConditionalOnBean(com.api.audit.spi.AuditLogStore.class)
  @ConditionalOnMissingBean
  public ApiLogListener apiLogListener(
      com.api.audit.spi.AuditLogStore store, JsonMasker jsonMasker, AuditMetrics auditMetrics) {
    return new ApiLogListener(store, jsonMasker, auditMetrics);
  }
}
