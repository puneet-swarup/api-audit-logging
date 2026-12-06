package com.api.audit.security;

import com.api.audit.context.CorrelationContext;
import com.api.audit.event.ApiLogEvent;
import com.api.audit.model.AuditLogRecord;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.event.AbstractAuthenticationFailureEvent;
import org.springframework.security.authentication.event.InteractiveAuthenticationSuccessEvent;
import org.springframework.security.authentication.event.LogoutSuccessEvent;
import org.springframework.security.authorization.event.AuthorizationDeniedEvent;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.session.SessionFixationProtectionEvent;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Turns Spring Security authentication and authorization events into audit records.
 *
 * <p><b>Which events, and why not others.</b> A form login publishes {@code
 * AuthenticationSuccessEvent} from the {@code ProviderManager} and then {@code
 * InteractiveAuthenticationSuccessEvent} from the authentication filter. Auditing both would double
 * every login, so only the interactive event is recorded — it also carries the authenticated token,
 * while the provider event carries the pre-authentication request token. Failures, authorization
 * denials and logouts have a single event each.
 *
 * <p><b>Why listeners never throw.</b> These events are published synchronously on the thread that is
 * performing the login or the authorization decision. An exception here would propagate into {@code
 * ProviderManager} and break the login itself, so every handler catches and logs.
 *
 * <p><b>Why the request is read defensively.</b> Depending on where in the chain the event is
 * published, the request may or may not be bound to the current thread, and the correlation ID is only
 * in the MDC if the audit filter ran first. Both are read best-effort; the record is still useful
 * without them.
 *
 * @author Puneet Swarup
 */
@Slf4j
public class SecurityAuditEventListener {

  static final String LOGIN_SUCCESS = "auth.login.success";
  static final String LOGIN_FAILURE = "auth.login.failure";
  static final String AUTHORIZATION_DENIED = "auth.authz.denied";
  static final String LOGOUT = "auth.logout";
  static final String SESSION_FIXATION = "auth.session.fixation";

  private final ApplicationEventPublisher publisher;
  private final String serviceName;
  private final SecurityAuditProperties properties;

  /**
   * Creates the listener.
   *
   * @param publisher publishes audit records to the async pipeline
   * @param serviceName the service name recorded on every audit record
   * @param properties the security-audit settings
   */
  public SecurityAuditEventListener(
      ApplicationEventPublisher publisher, String serviceName, SecurityAuditProperties properties) {
    this.publisher = publisher;
    this.serviceName = serviceName;
    this.properties = properties;
  }

  /**
   * Records an interactive login: form login, HTTP basic, or any filter that completes authentication.
   *
   * @param event the Spring Security event
   */
  @org.springframework.context.event.EventListener
  public void onInteractiveAuthenticationSuccess(InteractiveAuthenticationSuccessEvent event) {
    handle(
        LOGIN_SUCCESS,
        () -> {
          Authentication authentication = event.getAuthentication();
          if (skipTokenAuthentication(authentication)) {
            return null;
          }
          Map<String, String> tags = new LinkedHashMap<>();
          tags.put("eventClass", event.getClass().getSimpleName());
          if (event.getGeneratedBy() != null) {
            tags.put("generatedBy", event.getGeneratedBy().getSimpleName());
          }
          tags.put("authMechanism", mechanismOf(authentication));
          return record(LOGIN_SUCCESS, authentication.getName(), null, null, tags);
        });
  }

  /**
   * Records a failed authentication, with the exception type as the error type.
   *
   * @param event the Spring Security failure event
   */
  @org.springframework.context.event.EventListener
  public void onAuthenticationFailure(AbstractAuthenticationFailureEvent event) {
    handle(
        LOGIN_FAILURE,
        () -> {
          Authentication authentication = event.getAuthentication();
          if (skipTokenAuthentication(authentication)) {
            return null;
          }
          Throwable failure = event.getException();
          Map<String, String> tags = new LinkedHashMap<>();
          tags.put("eventClass", event.getClass().getSimpleName());
          return record(
              LOGIN_FAILURE,
              authentication == null ? null : authentication.getName(),
              failure == null ? "AuthenticationFailure" : failure.getClass().getSimpleName(),
              failure == null ? null : failure.getMessage(),
              tags);
        });
  }

  /**
   * Records an authorization denial from either the web filter chain or method security.
   *
   * @param event the Spring Security denial event
   */
  @org.springframework.context.event.EventListener
  public void onAuthorizationDenied(AuthorizationDeniedEvent<?> event) {
    handle(
        AUTHORIZATION_DENIED,
        () -> {
          Map<String, String> tags = new LinkedHashMap<>();
          tags.put("eventClass", event.getClass().getSimpleName());
          Object source = event.getObject();
          if (source instanceof HttpServletRequest errorRequest
              && errorRequest.getDispatcherType() == jakarta.servlet.DispatcherType.ERROR) {
            // The security chain is mapped on the ERROR dispatch too, so the same denial would be
            // recorded twice: once on REQUEST and once while rendering the error page.
            return null;
          }
          String url = null;
          String description = null;
          if (source instanceof HttpServletRequest request) {
            url = request.getRequestURI();
            tags.put("authzSource", "web");
          } else if (source instanceof org.aopalliance.intercept.MethodInvocation invocation) {
            java.lang.reflect.Method method = invocation.getMethod();
            description =
                "Access denied to "
                    + method.getDeclaringClass().getSimpleName()
                    + "."
                    + method.getName()
                    + "()";
            tags.put("authzSource", "method");
          } else if (source != null) {
            description = "Access denied to " + source;
            tags.put("authzSource", "method");
          }
          Authentication authentication = resolve(event);
          String principal = principalOf(authentication);
          // The status is inferred, never observed: the event is published before the response is
          // written. Tag it on every denial, anonymous or not.
          tags.put("statusInferred", "true");
          Object result = event.getAuthorizationResult();
          if (result != null) {
            tags.put("authorizationResult", result.getClass().getSimpleName());
          }
          return record(
              AUTHORIZATION_DENIED,
              principal,
              "AuthorizationDenied",
              result == null ? null : result.toString(),
              tags,
              url,
              description,
              principal == null ? 401 : 403);
        });
  }

  /**
   * Records a logout. The security context is already cleared and the session invalidated when this
   * event is published, so the principal is read from the event alone.
   *
   * @param event the Spring Security logout event
   */
  @org.springframework.context.event.EventListener
  public void onLogoutSuccess(LogoutSuccessEvent event) {
    handle(
        LOGOUT,
        () -> {
          Authentication authentication = event.getAuthentication();
          Map<String, String> tags = new LinkedHashMap<>();
          tags.put("eventClass", event.getClass().getSimpleName());
          return record(LOGOUT, authentication == null ? null : authentication.getName(), null, null, tags);
        });
  }

  /**
   * Records a session fixation protection event, which is a strong signal when investigating session
   * hijacking.
   *
   * @param event the Spring Security session event
   */
  @org.springframework.context.event.EventListener
  public void onSessionFixation(SessionFixationProtectionEvent event) {
    if (!properties.isCaptureSessionEvents()) {
      return;
    }
    handle(
        SESSION_FIXATION,
        () -> {
          Authentication authentication = event.getAuthentication();
          Map<String, String> tags = new LinkedHashMap<>();
          tags.put("eventClass", event.getClass().getSimpleName());
          return record(
              SESSION_FIXATION,
              authentication == null ? null : authentication.getName(),
              null,
              null,
              tags);
        });
  }

  private void handle(String type, java.util.function.Supplier<AuditLogRecord> builder) {
    if (!properties.isEnabled()) {
      return;
    }
    try {
      AuditLogRecord record = builder.get();
      if (record != null) {
        publisher.publishEvent(new ApiLogEvent(record));
      }
    } catch (RuntimeException | LinkageError ex) {
      // These events are published synchronously inside the login and authorization paths: an
      // exception here would break authentication itself. LinkageError covers the case where an
      // optional class is missing at runtime; JVM-fatal errors still propagate.
      log.error("[AuditLog] failed to audit a {} event: {}", type, ex.getMessage());
    }
  }

  private AuditLogRecord record(
      String type,
      String principalName,
      String errorType,
      String errorMessage,
      Map<String, String> tags) {
    return record(type, principalName, errorType, errorMessage, tags, null, null, null);
  }

  private AuditLogRecord record(
      String type,
      String principalName,
      String errorType,
      String errorMessage,
      Map<String, String> tags,
      String url,
      String description,
      Integer httpStatus) {
    HttpServletRequest request = currentRequest();
    String requestUrl = url;
    if (requestUrl == null && request != null) {
      requestUrl = request.getRequestURI();
    }
    return AuditLogRecord.builder()
        .serviceName(serviceName)
        .type(type)
        .description(description)
        .url(requestUrl)
        .queryString(request == null ? null : request.getQueryString())
        .method(request == null ? null : request.getMethod())
        .clientIp(request == null ? null : request.getRemoteAddr())
        .userAgent(request == null ? null : request.getHeader("User-Agent"))
        .httpStatus(httpStatus)
        .principalName(principalName)
        .errorType(errorType)
        .errorMessage(errorMessage)
        .correlationId(MDC.get(CorrelationContext.CORRELATION_ID_HEADER))
        .tags(tags)
        .timestamp(LocalDateTime.now())
        .build();
  }

  private HttpServletRequest currentRequest() {
    try {
      if (RequestContextHolder.getRequestAttributes()
          instanceof ServletRequestAttributes attributes) {
        return attributes.getRequest();
      }
    } catch (RuntimeException ex) {
      log.debug("[AuditLog] no request bound while auditing a security event: {}", ex.getMessage());
    }
    return null;
  }

  private Authentication resolve(AuthorizationDeniedEvent<?> event) {
    try {
      java.util.function.Supplier<Authentication> supplier = event.getAuthentication();
      return supplier == null ? null : supplier.get();
    } catch (RuntimeException ex) {
      // The supplier reads SecurityContextHolder lazily and throws when it is empty.
      return null;
    }
  }

  private String principalOf(Authentication authentication) {
    if (authentication == null || !authentication.isAuthenticated()) {
      return null;
    }
    String name = authentication.getName();
    return "anonymousUser".equals(name) ? null : name;
  }

  private boolean skipTokenAuthentication(Authentication authentication) {
    if (properties.isCaptureTokenAuthentication() || authentication == null) {
      return false;
    }
    String name = authentication.getClass().getSimpleName();
    // Deliberately does NOT match OAuth2: an OAuth2/OIDC login is an interactive login that happens
    // once, whereas a bearer/JWT token authenticates every request on a resource server.
    return name.contains("BearerToken") || name.contains("Jwt");
  }

  private String mechanismOf(Authentication authentication) {
    if (authentication == null) {
      return "unknown";
    }
    String name = authentication.getClass().getSimpleName();
    if (name.contains("UsernamePassword")) {
      return "form";
    }
    // OAuth2/OIDC is an interactive login and is recorded; it must not be labelled as token auth,
    // which the README describes as the bearer/JWT case that is skipped by default.
    if (name.contains("OAuth2")) {
      return "oauth2";
    }
    if (name.contains("BearerToken") || name.contains("Jwt")) {
      return "token";
    }
    if (name.contains("RememberMe")) {
      return "remember-me";
    }
    if (name.contains("Anonymous")) {
      return "anonymous";
    }
    return "other";
  }
}
