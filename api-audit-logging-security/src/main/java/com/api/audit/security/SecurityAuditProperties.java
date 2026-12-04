package com.api.audit.security;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration for auditing Spring Security authentication and authorization events.
 *
 * @author Puneet Swarup
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "audit.logging.security")
public class SecurityAuditProperties {

  /** Whether authentication, authorization and logout events are audited. */
  private boolean enabled = true;

  /**
   * Whether session-fixation events are audited. They are on by default because they are rare and
   * useful when investigating session hijacking, but they are noise on high-login systems.
   */
  private boolean captureSessionEvents = true;

  /**
   * Whether a token-authenticated request (bearer/JWT) is audited on every request. Off by default:
   * a resource server authenticates every call, so recording each one as a login would bury the real
   * login events.
   */
  private boolean captureTokenAuthentication = false;
}
