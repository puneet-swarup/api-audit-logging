package com.api.audit.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.security.authorization.AuthorizationEventPublisher;
import org.springframework.security.authorization.SpringAuthorizationEventPublisher;
import org.springframework.security.authentication.event.AbstractAuthenticationEvent;
import org.springframework.security.web.authentication.session.SessionFixationProtectionEvent;

/**
 * Registers the security audit listener when Spring Security is on the classpath.
 *
 * <p>Two beans are needed for complete coverage. The listener records the events. The {@link
 * AuthorizationEventPublisher} is required because method security defaults to a no-op publisher, so
 * {@code @PreAuthorize} denials would otherwise never be published; the web filter chain falls back to
 * one on its own, but declaring it explicitly covers both paths.
 *
 * @author Puneet Swarup
 */
@AutoConfiguration
@ConditionalOnClass({
  AbstractAuthenticationEvent.class,
  AuthorizationEventPublisher.class,
  HttpServletRequest.class,
  SessionFixationProtectionEvent.class
})
@ConditionalOnProperty(
    prefix = "audit.logging.security",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
@ConditionalOnProperty(
    prefix = "audit.logging",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
@EnableConfigurationProperties(SecurityAuditProperties.class)
public class SecurityAuditAutoConfiguration {

  /**
   * Creates the listener that maps security events to audit records.
   *
   * @param publisher the application event publisher the audit pipeline listens on
   * @param securityProperties the security-audit settings
   * @param serviceName the host service name
   * @return the listener bean
   */
  @Bean
  @ConditionalOnMissingBean
  public SecurityAuditEventListener securityAuditEventListener(
      ApplicationEventPublisher publisher,
      SecurityAuditProperties securityProperties,
      @Value("${spring.application.name:unknown-service}") String serviceName) {
    return new SecurityAuditEventListener(publisher, serviceName, securityProperties);
  }

  /**
   * Publishes authorization events for method security, which is a no-op by default.
   *
   * @param publisher the application event publisher
   * @return the authorization event publisher
   */
  @Bean
  @ConditionalOnMissingBean
  public AuthorizationEventPublisher auditAuthorizationEventPublisher(
      ApplicationEventPublisher publisher) {
    return new SpringAuthorizationEventPublisher(publisher);
  }
}
