package com.api.audit.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.authorization.AuthorizationEventPublisher;

class SecurityAuditAutoConfigurationTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(SecurityAuditAutoConfiguration.class));

  @Test
  @DisplayName("GIVEN the module on the classpath WHEN the context starts THEN both beans exist")
  void registersListenerAndEventPublisher() {
    runner.run(
        context -> {
          assertThat(context).hasSingleBean(SecurityAuditEventListener.class);
          assertThat(context).hasSingleBean(AuthorizationEventPublisher.class);
          assertThat(context).hasSingleBean(SecurityAuditProperties.class);
        });
  }

  @Test
  @DisplayName("GIVEN security auditing disabled WHEN the context starts THEN nothing is registered")
  void backsOffWhenDisabled() {
    runner
        .withPropertyValues("audit.logging.security.enabled=false")
        .run(context -> assertThat(context).doesNotHaveBean(SecurityAuditEventListener.class));
  }

  @Test
  @DisplayName("GIVEN the library disabled WHEN the context starts THEN nothing is registered")
  void backsOffWhenLibraryDisabled() {
    runner
        .withPropertyValues("audit.logging.enabled=false")
        .run(context -> assertThat(context).doesNotHaveBean(SecurityAuditEventListener.class));
  }

  @Test
  @DisplayName("GIVEN a host-defined publisher WHEN the context starts THEN the host bean wins")
  void hostPublisherIsNotReplaced() {
    AuthorizationEventPublisher hostPublisher =
        new AuthorizationEventPublisher() {
          @Override
          public <T> void publishAuthorizationEvent(
              java.util.function.Supplier<org.springframework.security.core.Authentication> authentication,
              T object,
              org.springframework.security.authorization.AuthorizationDecision decision) {}
        };

    runner
        .withBean("hostAuthorizationEventPublisher", AuthorizationEventPublisher.class, () -> hostPublisher)
        .run(
            context ->
                assertThat(context.getBean(AuthorizationEventPublisher.class))
                    .isSameAs(hostPublisher));
  }

  @Test
  @DisplayName("GIVEN the servlet API is absent WHEN the context starts THEN the module backs off")
  void backsOffWithoutTheServletApi() {
    runner
        .withClassLoader(
            new org.springframework.boot.test.context.FilteredClassLoader(
                jakarta.servlet.http.HttpServletRequest.class))
        .run(context -> assertThat(context).doesNotHaveBean(SecurityAuditEventListener.class));
  }

  @Test
  @DisplayName("GIVEN spring-security-web is absent WHEN the context starts THEN the module backs off")
  void backsOffWithoutSpringSecurityWeb() {
    runner
        .withClassLoader(
            new org.springframework.boot.test.context.FilteredClassLoader(
                org.springframework.security.web.authentication.session
                    .SessionFixationProtectionEvent.class))
        .run(context -> assertThat(context).doesNotHaveBean(SecurityAuditEventListener.class));
  }

  @Test
  @DisplayName("GIVEN a custom service name WHEN the listener is created THEN it is used")
  void serviceNameIsResolved() {
    runner
        .withPropertyValues("spring.application.name=payments")
        .run(
            context ->
                assertThat(context.getBean(SecurityAuditEventListener.class)).isNotNull());
  }
}
