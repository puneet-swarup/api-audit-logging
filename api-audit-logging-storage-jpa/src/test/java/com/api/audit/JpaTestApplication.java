package com.api.audit;

import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;

/**
 * Minimal configuration for the JPA slice tests.
 *
 * <p>It lives in {@code com.api.audit} so component, entity and repository scanning covers the
 * library packages, and it is test-only: the module itself ships an auto-configuration rather than an
 * application class.
 *
 * @author Puneet Swarup
 */
@SpringBootConfiguration
@EnableAutoConfiguration
public class JpaTestApplication {}
