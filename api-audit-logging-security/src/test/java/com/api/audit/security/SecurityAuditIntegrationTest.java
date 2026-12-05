package com.api.audit.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;

import com.api.audit.model.AuditLogRecord;
import com.api.audit.query.AuditLogQuery;
import com.api.audit.storage.memory.InMemoryAuditLogStore;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.web.servlet.MockMvc;

/**
 * End-to-end test: a real form login through the security filter chain must produce an audit record
 * in the configured store, through the real async listener and masking pipeline.
 *
 * <p>The unit tests construct Spring Security events by hand; this one proves the wiring — that the
 * listener is registered, the event reaches the pipeline, and the record is searchable.
 *
 * @author Puneet Swarup
 */
@SpringBootTest(
    classes = SecurityAuditIntegrationTest.TestApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.MOCK,
    properties = {
      "spring.application.name=it-app",
      "audit.logging.storage.type=memory",
      "audit.logging.async.core-pool-size=1"
    })
@AutoConfigureMockMvc
class SecurityAuditIntegrationTest {

  @Autowired private MockMvc mockMvc;
  @Autowired private InMemoryAuditLogStore store;

  @Test
  @DisplayName("GIVEN valid credentials WHEN logging in over HTTP THEN a success record is stored")
  void loginOverHttpIsAudited() {
    try {
      mockMvc
          .perform(formLogin("/login").user("alice").password("secret"))
          .andExpect(authenticated().withUsername("alice"));
    } catch (Exception ex) {
      throw new AssertionError(ex);
    }

    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(
            () -> {
              AuditLogRecord record = firstRecordOfType("auth.login.success");
              assertThat(record.getPrincipalName()).isEqualTo("alice");
              assertThat(record.getServiceName()).isEqualTo("it-app");
            });
  }

  @Test
  @DisplayName("GIVEN a wrong password WHEN logging in over HTTP THEN a failure record is stored")
  void failedLoginOverHttpIsAudited() {
    try {
      mockMvc
          .perform(formLogin("/login").user("alice").password("wrong"))
          .andExpect(unauthenticated());
    } catch (Exception ex) {
      throw new AssertionError(ex);
    }

    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(
            () -> {
              AuditLogRecord record = firstRecordOfType("auth.login.failure");
              assertThat(record.getPrincipalName()).isEqualTo("alice");
              assertThat(record.getErrorType()).isEqualTo("BadCredentialsException");
            });
  }

  private AuditLogRecord firstRecordOfType(String type) {
    var page = store.search(AuditLogQuery.builder().type(type).size(10).build());
    assertThat(page.getContent()).as("records of type %s", type).isNotEmpty();
    return page.getContent().get(0);
  }

  /** Minimal application: form login, one user, the memory store from the storage module. */
  @SpringBootApplication
  static class TestApplication {

    @Bean
    UserDetailsService userDetailsService() {
      return new InMemoryUserDetailsManager(
          User.withUsername("alice").password("{noop}secret").roles("USER").build());
    }

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
      http.authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
          .formLogin(Customizer.withDefaults())
          .csrf(csrf -> csrf.disable());
      return http.build();
    }
  }
}
