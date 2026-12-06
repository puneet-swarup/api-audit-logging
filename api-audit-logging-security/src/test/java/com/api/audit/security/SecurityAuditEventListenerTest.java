package com.api.audit.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.api.audit.event.ApiLogEvent;
import com.api.audit.model.AuditLogRecord;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;
import org.springframework.security.authentication.event.InteractiveAuthenticationSuccessEvent;
import org.springframework.security.authentication.event.LogoutSuccessEvent;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.event.AuthorizationDeniedEvent;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.session.SessionFixationProtectionEvent;

class SecurityAuditEventListenerTest {

  private final List<ApiLogEvent> published = new ArrayList<>();
  private SecurityAuditProperties properties;
  private SecurityAuditEventListener listener;
  private final Authentication alice = new TestingAuthenticationToken("alice", "n/a", "ROLE_USER");

  /** Target of the method-security denial test. */
  private static final class SampleService {
    @SuppressWarnings("unused")
    void delete() {}
  }

  /** Stands in for an OAuth2/OIDC login token; these are interactive and must be recorded. */
  private static final class OAuth2AuthenticationToken extends TestingAuthenticationToken {
    private OAuth2AuthenticationToken() {
      super("oidc-user", "n/a", "ROLE_USER");
    }
  }

  /** Stands in for a JWT authentication; detection is by class name. */
  private static final class JwtAuthentication extends TestingAuthenticationToken {
    private JwtAuthentication() {
      super("jwt-principal", "n/a", "ROLE_USER");
    }
  }

  /** Stands in for a real bearer-token authentication; detection is by class name. */
  private static final class BearerTokenAuthentication extends TestingAuthenticationToken {
    private BearerTokenAuthentication() {
      super("token-principal", "n/a");
    }
  }

  @BeforeEach
  void setUp() {
    properties = new SecurityAuditProperties();
    ApplicationEventPublisher publisher = event -> published.add((ApiLogEvent) event);
    listener = new SecurityAuditEventListener(publisher, "orders", properties);
  }

  private AuditLogRecord record() {
    return published.get(0).record();
  }

  @Test
  @DisplayName("GIVEN an interactive login WHEN audited THEN a success record names the principal")
  void interactiveLoginIsRecorded() {
    listener.onInteractiveAuthenticationSuccess(
        new InteractiveAuthenticationSuccessEvent(alice, getClass()));

    assertThat(published).hasSize(1);
    assertThat(record().getType()).isEqualTo("auth.login.success");
    assertThat(record().getPrincipalName()).isEqualTo("alice");
    assertThat(record().getServiceName()).isEqualTo("orders");
    assertThat(record().getTags()).containsEntry("authMechanism", "other");
  }

  @Test
  @DisplayName("GIVEN a failed login WHEN audited THEN the exception type is the error type")
  void failedLoginIsRecorded() {
    listener.onAuthenticationFailure(
        new AuthenticationFailureBadCredentialsEvent(
            new TestingAuthenticationToken("alice", "wrong"), new BadCredentialsException("Bad credentials")));

    assertThat(record().getType()).isEqualTo("auth.login.failure");
    assertThat(record().getPrincipalName()).isEqualTo("alice");
    assertThat(record().getErrorType()).isEqualTo("BadCredentialsException");
    assertThat(record().getErrorMessage()).isEqualTo("Bad credentials");
  }

  @Test
  @DisplayName("GIVEN a web authorization denial WHEN audited THEN the URL and status are recorded")
  void webDenialIsRecorded() {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/admin/users");

    listener.onAuthorizationDenied(
        new AuthorizationDeniedEvent<>(
            () -> alice, request, (org.springframework.security.authorization.AuthorizationResult) new AuthorizationDecision(false)));

    assertThat(record().getType()).isEqualTo("auth.authz.denied");
    assertThat(record().getPrincipalName()).isEqualTo("alice");
    assertThat(record().getUrl()).isEqualTo("/admin/users");
    assertThat(record().getHttpStatus()).isEqualTo(403);
    assertThat(record().getTags()).containsEntry("authzSource", "web");
  }

  @Test
  @DisplayName("GIVEN an anonymous denial WHEN audited THEN no principal is claimed and 401 is recorded")
  void anonymousDenialIsRecordedWithoutAPrincipal() {
    Authentication anonymous = new TestingAuthenticationToken("anonymousUser", "n/a");
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/admin");

    listener.onAuthorizationDenied(
        new AuthorizationDeniedEvent<>(() -> anonymous, request, new AuthorizationDecision(false)));

    assertThat(record().getPrincipalName()).isNull();
    assertThat(record().getHttpStatus()).isEqualTo(401);
  }

  @Test
  @DisplayName("GIVEN a logout WHEN audited THEN the principal is recorded")
  void logoutIsRecorded() {
    listener.onLogoutSuccess(new LogoutSuccessEvent(alice));

    assertThat(record().getType()).isEqualTo("auth.logout");
    assertThat(record().getPrincipalName()).isEqualTo("alice");
  }

  @Test
  @DisplayName("GIVEN a session fixation event WHEN audited THEN it is recorded")
  void sessionFixationIsRecorded() {
    listener.onSessionFixation(new SessionFixationProtectionEvent(alice, "old", "new"));

    assertThat(record().getType()).isEqualTo("auth.session.fixation");
  }

  @Test
  @DisplayName("GIVEN session events disabled WHEN one fires THEN nothing is recorded")
  void sessionEventsCanBeDisabled() {
    properties.setCaptureSessionEvents(false);

    listener.onSessionFixation(new SessionFixationProtectionEvent(alice, "old", "new"));

    assertThat(published).isEmpty();
  }

  @Test
  @DisplayName("GIVEN an OAuth2 login WHEN audited THEN it is recorded like any other login")
  void oauth2LoginIsRecorded() {
    listener.onInteractiveAuthenticationSuccess(
        new InteractiveAuthenticationSuccessEvent(new OAuth2AuthenticationToken(), getClass()));

    assertThat(published).hasSize(1);
    assertThat(record().getType()).isEqualTo("auth.login.success");
    assertThat(record().getPrincipalName()).isEqualTo("oidc-user");
    // An OIDC login is interactive, so it is not labelled as token auth.
    assertThat(record().getTags()).containsEntry("authMechanism", "oauth2");
  }

  @Test
  @DisplayName("GIVEN a JWT authentication WHEN audited THEN it is skipped by default")
  void jwtAuthenticationIsSkippedByDefault() {
    listener.onInteractiveAuthenticationSuccess(
        new InteractiveAuthenticationSuccessEvent(new JwtAuthentication(), getClass()));

    assertThat(published).isEmpty();
  }

  @Test
  @DisplayName("GIVEN token capture enabled WHEN a JWT login fires THEN it is tagged as token auth")
  void jwtAuthenticationCanBeEnabled() {
    properties.setCaptureTokenAuthentication(true);

    listener.onInteractiveAuthenticationSuccess(
        new InteractiveAuthenticationSuccessEvent(new JwtAuthentication(), getClass()));

    assertThat(published).hasSize(1);
    assertThat(record().getTags()).containsEntry("authMechanism", "token");
  }

  @Test
  @DisplayName("GIVEN a JWT failure WHEN token capture is off THEN it is not recorded")
  void jwtFailureIsSkippedByDefault() {
    listener.onAuthenticationFailure(
        new AuthenticationFailureBadCredentialsEvent(
            new JwtAuthentication(), new BadCredentialsException("invalid token")));

    assertThat(published).isEmpty();
  }

  @Test
  @DisplayName("GIVEN a token failure WHEN token capture is off THEN it is not recorded")
  void tokenFailureIsSkippedByDefault() {
    listener.onAuthenticationFailure(
        new AuthenticationFailureBadCredentialsEvent(
            new BearerTokenAuthentication(), new BadCredentialsException("invalid token")));

    assertThat(published).isEmpty();
  }

  @Test
  @DisplayName("GIVEN a method-security denial WHEN audited THEN the method is described")
  void methodDenialIsRecorded() {
    org.aopalliance.intercept.MethodInvocation invocation =
        org.mockito.Mockito.mock(org.aopalliance.intercept.MethodInvocation.class);
    java.lang.reflect.Method delete = null;
    for (java.lang.reflect.Method candidate : SampleService.class.getDeclaredMethods()) {
      if ("delete".equals(candidate.getName())) {
        delete = candidate;
      }
    }
    org.mockito.Mockito.when(invocation.getMethod()).thenReturn(delete);

    listener.onAuthorizationDenied(
        new AuthorizationDeniedEvent<>(
            () -> alice,
            invocation,
            (org.springframework.security.authorization.AuthorizationResult)
                new AuthorizationDecision(false)));

    assertThat(record().getType()).isEqualTo("auth.authz.denied");
    assertThat(record().getTags()).containsEntry("authzSource", "method");
    assertThat(record().getDescription()).isEqualTo("Access denied to SampleService.delete()");
  }

  @Test
  @DisplayName("GIVEN a denial during ERROR dispatch WHEN audited THEN it is not recorded twice")
  void errorDispatchDenialIsSkipped() {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/admin");
    request.setDispatcherType(jakarta.servlet.DispatcherType.ERROR);

    listener.onAuthorizationDenied(
        new AuthorizationDeniedEvent<>(
            () -> alice,
            request,
            (org.springframework.security.authorization.AuthorizationResult)
                new AuthorizationDecision(false)));

    assertThat(published).isEmpty();
  }

  @Test
  @DisplayName("GIVEN a bound request WHEN a denial fires THEN request fields are recorded")
  void requestFieldsAreRecordedWhenBound() {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/admin/users");
    request.setRemoteAddr("203.0.113.7");
    request.addHeader("User-Agent", "curl/8");
    request.setQueryString("page=2");
    org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
        new org.springframework.web.context.request.ServletRequestAttributes(request));

    try {
      listener.onAuthorizationDenied(
          new AuthorizationDeniedEvent<>(
              () -> alice,
              request,
              (org.springframework.security.authorization.AuthorizationResult)
                  new AuthorizationDecision(false)));
    } finally {
      org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
    }

    assertThat(record().getClientIp()).isEqualTo("203.0.113.7");
    assertThat(record().getUserAgent()).isEqualTo("curl/8");
    assertThat(record().getQueryString()).isEqualTo("page=2");
    assertThat(record().getMethod()).isEqualTo("GET");
  }

  @Test
  @DisplayName("GIVEN the listener disabled WHEN an event fires THEN nothing is recorded")
  void listenerCanBeDisabled() {
    properties.setEnabled(false);

    listener.onInteractiveAuthenticationSuccess(
        new InteractiveAuthenticationSuccessEvent(alice, getClass()));

    assertThat(published).isEmpty();
  }

  @Test
  @DisplayName("GIVEN a token authentication WHEN audited THEN it is skipped by default")
  void tokenAuthenticationIsSkippedByDefault() {
    listener.onInteractiveAuthenticationSuccess(
        new InteractiveAuthenticationSuccessEvent(new BearerTokenAuthentication(), getClass()));

    assertThat(published).isEmpty();
  }

  @Test
  @DisplayName("GIVEN token capture enabled WHEN a token login fires THEN it is recorded")
  void tokenAuthenticationCanBeEnabled() {
    properties.setCaptureTokenAuthentication(true);
    listener.onInteractiveAuthenticationSuccess(
        new InteractiveAuthenticationSuccessEvent(new BearerTokenAuthentication(), getClass()));

    assertThat(published).hasSize(1);
    assertThat(record().getTags()).containsEntry("authMechanism", "token");
  }

  @Test
  @DisplayName("GIVEN a publisher that fails WHEN an event fires THEN the login is not broken")
  void publisherFailureNeverPropagates() {
    SecurityAuditEventListener failing =
        new SecurityAuditEventListener(
            event -> {
              throw new IllegalStateException("store is down");
            },
            "orders",
            properties);

    assertThatCode(
            () ->
                failing.onInteractiveAuthenticationSuccess(
                    new InteractiveAuthenticationSuccessEvent(alice, getClass())))
        .doesNotThrowAnyException();
  }
}
