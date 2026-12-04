package com.api.audit.examples.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Demonstrates auditing Spring Security events.
 *
 * <p>With the {@code api-audit-logging-security} module on the classpath, these flows produce audit
 * records without any code in the endpoints:
 *
 * <ul>
 *   <li>{@code POST /login} with a valid user → {@code auth.login.success}
 *   <li>{@code POST /login} with a wrong password → {@code auth.login.failure}
 *   <li>{@code GET /security/admin/report} as a non-admin → {@code auth.authz.denied} (method security)
 *   <li>{@code POST /logout} → {@code auth.logout}
 * </ul>
 *
 * <p>Run it under the {@code security-example} profile:
 *
 * <pre>
 * ./gradlew :api-audit-logging-examples:bootRun --args='--spring.profiles.active=security-example'
 *
 * curl -c cookies -X POST -d "username=alice&amp;password=secret" localhost:8080/login
 * curl -b cookies localhost:8080/security/admin/report          # 403 → auth.authz.denied
 * curl -X POST -d "username=alice&amp;password=wrong" localhost:8080/login   # auth.login.failure
 * curl -b cookies -X POST localhost:8080/logout                 # auth.logout
 * curl localhost:8080/internal/audit-logs -H "X-Audit-Api-Key: change-me"
 * </pre>
 *
 * <p>Outside that profile the application permits every request, so the other examples keep working
 * without a login screen even though Spring Security is on the classpath.
 *
 * @author Puneet Swarup
 */
@Configuration
@EnableMethodSecurity
public class SecurityEventsExample {

  /**
   * Keeps the other examples reachable when the security example is not active.
   *
   * @param http the security builder
   * @return a permit-all filter chain
   * @throws Exception if the chain cannot be built
   */
  @Bean
  @Profile("!security-example")
  public SecurityFilterChain permitAllFilterChain(HttpSecurity http) throws Exception {
    http.authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
        .csrf(csrf -> csrf.disable());
    return http.build();
  }

  /**
   * Two demo users for the form-login example.
   *
   * @return an in-memory user store
   */
  @Bean
  @Profile("security-example")
  public UserDetailsService securityExampleUsers() {
    return new InMemoryUserDetailsManager(
        User.withUsername("alice").password("{noop}secret").roles("USER").build(),
        User.withUsername("admin").password("{noop}admin").roles("USER", "ADMIN").build());
  }

  /**
   * Form login for the demo, so the authentication events actually fire.
   *
   * @param http the security builder
   * @return the filter chain
   * @throws Exception if the chain cannot be built
   */
  @Bean
  @Profile("security-example")
  public SecurityFilterChain formLoginFilterChain(HttpSecurity http) throws Exception {
    http.authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
        .formLogin(Customizer.withDefaults())
        .csrf(csrf -> csrf.disable());
    return http.build();
  }

  /** Endpoints that produce the events. */
  @RestController
  static class SecurityEventsController {

    /**
     * A public endpoint, to contrast with the protected one.
     *
     * @return a greeting
     */
    @GetMapping("/security/public")
    String open() {
      return "anyone can read this";
    }

    /**
     * A method-secured endpoint; calling it as a non-admin produces an authorization denial event.
     *
     * @return a report
     */
    @GetMapping("/security/admin/report")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('ADMIN')")
    String report() {
      return "admin only";
    }
  }
}
