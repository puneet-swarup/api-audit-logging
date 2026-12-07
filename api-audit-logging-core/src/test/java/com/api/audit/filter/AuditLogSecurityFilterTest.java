package com.api.audit.filter;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.api.audit.config.AuditLoggingProperties;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class AuditLogSecurityFilterTest {

  private AuditLoggingProperties properties;
  private AuditLogSecurityFilter filter;
  private FilterChain chain;

  @BeforeEach
  void setUp() {
    properties = new AuditLoggingProperties();
    filter = new AuditLogSecurityFilter(properties);
    chain = mock(FilterChain.class);
  }

  @Test
  @DisplayName("Non-audit paths pass through without any key check")
  void nonAuditPath_passesThrough() throws Exception {
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/hello");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilterInternal(req, res, chain);

    verify(chain).doFilter(req, res);
    assertThat(res.getStatus()).isEqualTo(200);
  }

  @Test
  @DisplayName("Audit path blocked with 403 when no API key is configured")
  void auditPath_noKeyConfigured_returns403() throws Exception {
    properties.getInternal().setApiKey(null);
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/audit-logs");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilterInternal(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(403);
    verifyNoInteractions(chain);
  }

  @Test
  @DisplayName("GIVEN a context path WHEN the protected endpoint is requested THEN the key check applies")
  void contextPathIsStrippedBeforeMatching() throws Exception {
    properties.getInternal().setApiKey(null);
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/orders/internal/audit-logs");
    req.setContextPath("/orders");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilterInternal(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(403);
    verifyNoInteractions(chain);
  }

  @Test
  @DisplayName("GIVEN a context path and a valid key WHEN requested THEN the chain is reached")
  void contextPathWithValidKey_passesThrough() throws Exception {
    properties.getInternal().setApiKey("secret");
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/orders/internal/audit-logs");
    req.setContextPath("/orders");
    req.addHeader(AuditLogSecurityFilter.API_KEY_HEADER, "secret");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilterInternal(req, res, chain);

    verify(chain).doFilter(req, res);
  }

  @Test
  @DisplayName("Audit path blocked with 403 when API key is blank")
  void auditPath_blankKeyConfigured_returns403() throws Exception {
    properties.getInternal().setApiKey("   ");
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/audit-logs");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilterInternal(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(403);
    verifyNoInteractions(chain);
  }

  @Test
  @DisplayName("Audit path blocked with 401 when wrong key is provided")
  void auditPath_wrongKey_returns401() throws Exception {
    properties.getInternal().setApiKey("correct-key");
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/audit-logs");
    req.addHeader(AuditLogSecurityFilter.API_KEY_HEADER, "wrong-key");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilterInternal(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(401);
    verifyNoInteractions(chain);
  }

  @Test
  @DisplayName("Audit path allowed with 200 when correct key is provided")
  void auditPath_correctKey_passes() throws Exception {
    properties.getInternal().setApiKey("my-secret");
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/audit-logs");
    req.addHeader(AuditLogSecurityFilter.API_KEY_HEADER, "my-secret");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilterInternal(req, res, chain);

    verify(chain).doFilter(req, res);
  }

  @Test
  @DisplayName("Lookalike path is NOT protected (prefix must not match)")
  void lookalikePath_isNotProtected() throws Exception {
    properties.getInternal().setApiKey(null);
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/audit-logs-evil");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilterInternal(req, res, chain);

    verify(chain).doFilter(req, res);
    assertThat(res.getStatus()).isEqualTo(200);
  }

  @Test
  @DisplayName("Child path is protected and requires the key")
  void childPath_isProtected() throws Exception {
    properties.getInternal().setApiKey("my-secret");
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/audit-logs/42");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilterInternal(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(401);
    verifyNoInteractions(chain);
  }

  @Test
  @DisplayName("GIVEN a rate limiter WHEN the caller exceeds it THEN the request is refused with 429")
  void rateLimitRefusesTheCaller() throws Exception {
    properties.getInternal().setApiKey("secret-key");
    InternalEndpointRateLimiter limiter = new InternalEndpointRateLimiter(1, 60_000, 100);
    AuditLogSecurityFilter limited = new AuditLogSecurityFilter(properties, limiter);
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/audit-logs");
    req.addHeader(AuditLogSecurityFilter.API_KEY_HEADER, "secret-key");
    req.setRemoteAddr("203.0.113.9");
    MockHttpServletResponse first = new MockHttpServletResponse();
    MockHttpServletResponse second = new MockHttpServletResponse();

    limited.doFilterInternal(req, first, chain);
    limited.doFilterInternal(req, second, chain);

    assertThat(first.getStatus()).isEqualTo(200);
    assertThat(second.getStatus()).isEqualTo(429);
    assertThat(second.getHeader("Retry-After")).isNotBlank();
    verify(chain, times(1)).doFilter(req, first);
  }

  @Test
  @DisplayName("GIVEN an unauthorised caller WHEN it floods the endpoint THEN it never reaches the limiter")
  void unauthenticatedRequestsAreNotRateLimited() throws Exception {
    properties.getInternal().setApiKey("secret-key");
    InternalEndpointRateLimiter limiter = new InternalEndpointRateLimiter(1, 60_000, 100);
    AuditLogSecurityFilter limited = new AuditLogSecurityFilter(properties, limiter);
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/audit-logs");
    req.addHeader(AuditLogSecurityFilter.API_KEY_HEADER, "wrong");
    req.setRemoteAddr("203.0.113.9");
    MockHttpServletResponse res = new MockHttpServletResponse();

    limited.doFilterInternal(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(401);
    assertThat(limiter.trackedCallers()).isZero();
  }

  @Test
  @DisplayName("GIVEN a path parameter WHEN requesting the endpoint THEN the key is still required")
  void pathParametersDoNotBypassTheKeyCheck() throws Exception {
    properties.getInternal().setApiKey("secret-key");
    MockHttpServletRequest req =
        new MockHttpServletRequest("GET", "/internal/audit-logs;jsessionid=abc123");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilterInternal(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(401);
    verify(chain, never()).doFilter(req, res);
  }

  @Test
  @DisplayName("GIVEN a duplicate slash WHEN requesting the endpoint THEN the key is still required")
  void duplicateSlashesDoNotBypassTheKeyCheck() throws Exception {
    properties.getInternal().setApiKey("secret-key");
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "//internal/audit-logs");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilterInternal(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(401);
    verify(chain, never()).doFilter(req, res);
  }

  @Test
  @DisplayName("GIVEN a trailing slash WHEN requesting the endpoint THEN the key is still required")
  void trailingSlashDoesNotBypassTheKeyCheck() throws Exception {
    properties.getInternal().setApiKey("secret-key");
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/audit-logs/");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilterInternal(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(401);
    verify(chain, never()).doFilter(req, res);
  }

  @Test
  @DisplayName("GIVEN an untrusted peer WHEN it sends X-Forwarded-For THEN the socket address is used")
  void forwardedHeaderIsIgnoredFromAnUntrustedPeer() {
    properties.getInternal().setApiKey("secret-key");
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/audit-logs");
    req.setRemoteAddr("203.0.113.5");
    req.addHeader("X-Forwarded-For", "198.51.100.9");

    assertThat(filter.clientAddress(req)).isEqualTo("203.0.113.5");
  }

  @Test
  @DisplayName("GIVEN a trusted proxy WHEN it forwards a chain THEN the right-most untrusted hop is used")
  void forwardedHeaderIsUsedBehindATrustedProxy() {
    properties.getInternal().setApiKey("secret-key");
    properties.getInternal().setTrustedProxies(java.util.List.of("10.0.0.0/8"));
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/audit-logs");
    req.setRemoteAddr("10.1.2.3");
    req.addHeader("X-Forwarded-For", "198.51.100.9, 10.9.9.9");

    assertThat(filter.clientAddress(req)).isEqualTo("198.51.100.9");
  }

  @Test
  @DisplayName("GIVEN an authenticated read WHEN it passes THEN the resolved address is pinned")
  void resolvedAddressIsPinnedForTheAccessRecord() throws Exception {
    properties.getInternal().setApiKey("secret-key");
    InternalEndpointRateLimiter limiter = new InternalEndpointRateLimiter(5, 60_000, 100);
    AuditLogSecurityFilter limited = new AuditLogSecurityFilter(properties, limiter);
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/audit-logs");
    req.addHeader(AuditLogSecurityFilter.API_KEY_HEADER, "secret-key");
    req.setRemoteAddr("203.0.113.7");
    MockHttpServletResponse res = new MockHttpServletResponse();

    limited.doFilterInternal(req, res, chain);

    assertThat(req.getAttribute(AuditLogSecurityFilter.CLIENT_ADDRESS_ATTRIBUTE))
        .isEqualTo("203.0.113.7");
  }

  private AuditLoggingProperties.Internal.NamedKey namedKey(String id, String key) {
    AuditLoggingProperties.Internal.NamedKey named =
        new AuditLoggingProperties.Internal.NamedKey();
    named.setId(id);
    named.setKey(key);
    return named;
  }

  @Test
  @DisplayName("GIVEN named keys WHEN one is presented THEN its name is recorded as the caller")
  void namedKeyIdentifiesTheCaller() throws Exception {
    properties.getInternal().setKeys(java.util.List.of(namedKey("soc-dashboard", "k1"),
        namedKey("puneet-laptop", "k2")));
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/audit-logs");
    req.addHeader(AuditLogSecurityFilter.API_KEY_HEADER, "k2");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilterInternal(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(200);
    assertThat(req.getAttribute(AuditLogSecurityFilter.CALLER_IDENTITY_ATTRIBUTE))
        .isEqualTo("puneet-laptop");
  }

  @Test
  @DisplayName("GIVEN named keys WHEN an unknown key is presented THEN it is rejected")
  void unknownNamedKeyIsRejected() throws Exception {
    properties.getInternal().setKeys(java.util.List.of(namedKey("soc", "k1")));
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/audit-logs");
    req.addHeader(AuditLogSecurityFilter.API_KEY_HEADER, "wrong");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilterInternal(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(401);
  }

  @Test
  @DisplayName("GIVEN named keys WHEN none is presented THEN it is rejected")
  void missingNamedKeyIsRejected() throws Exception {
    properties.getInternal().setKeys(java.util.List.of(namedKey("soc", "k1")));
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/audit-logs");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilterInternal(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(401);
  }

  @Test
  @DisplayName("GIVEN the single key WHEN presented THEN the caller is recorded as api-key")
  void singleKeyStillWorks() throws Exception {
    properties.getInternal().setApiKey("secret-key");
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/audit-logs");
    req.addHeader(AuditLogSecurityFilter.API_KEY_HEADER, "secret-key");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilterInternal(req, res, chain);

    assertThat(req.getAttribute(AuditLogSecurityFilter.CALLER_IDENTITY_ATTRIBUTE))
        .isEqualTo("api-key");
  }
}
