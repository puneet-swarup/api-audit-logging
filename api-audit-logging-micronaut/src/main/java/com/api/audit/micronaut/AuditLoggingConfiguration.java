package com.api.audit.micronaut;

import io.micronaut.context.annotation.ConfigurationProperties;
import java.util.ArrayList;
import java.util.List;

/**
 * Configuration for the Micronaut adapter, bound from {@code audit.logging.*}.
 *
 * <p>Deliberately smaller than the Spring configuration: this adapter captures inbound and outbound HTTP and
 * writes to a store. It does not reimplement sampling, retention or the internal endpoint, because those need
 * a storage backend and a web surface that belong to the application rather than to the adapter.
 *
 * @author Puneet Swarup
 */
@ConfigurationProperties("audit.logging")
public class AuditLoggingConfiguration {

  /** Whether auditing is active at all. */
  private boolean enabled = true;

  /**
   * The service name recorded on every record. Defaults to {@code micronaut.application.name}.
   */
  private String serviceName = "unknown-service";

  /** Whether request and response bodies are captured. Off by default: bodies are the expensive part. */
  private boolean captureBodies = false;

  /** Whether request and response headers are captured. */
  private boolean captureHeaders = true;

  /** Maximum body size captured, in characters; larger bodies are truncated with a marker. */
  private int maxBodySize = 8_192;

  /** Paths that are never audited, for example health checks and static assets. */
  private List<String> excludedPaths = new ArrayList<>(List.of("/health", "/health/**", "/favicon.ico"));

  /** Whether the outbound client filter is active. */
  private boolean captureOutbound = true;

  /**
   * Reports whether a path should be audited.
   *
   * @param path the request path
   * @return {@code true} when the path is not excluded
   */
  public boolean shouldAudit(String path) {
    if (!enabled || path == null) {
      return false;
    }
    for (String pattern : excludedPaths) {
      if (pattern == null || pattern.isBlank()) {
        continue;
      }
      if (matches(pattern, path)) {
        return false;
      }
    }
    return true;
  }

  private boolean matches(String pattern, String path) {
    if (pattern.endsWith("/**")) {
      return path.startsWith(pattern.substring(0, pattern.length() - 3));
    }
    return pattern.equals(path);
  }

  /**
   * Reports the configured service name.
   *
   * @return the service name
   */
  public String getServiceName() {
    return serviceName;
  }

  /**
   * Sets the service name.
   *
   * @param serviceName the service name
   */
  public void setServiceName(String serviceName) {
    this.serviceName = serviceName;
  }

  /**
   * Reports whether auditing is enabled.
   *
   * @return {@code true} when enabled
   */
  public boolean isEnabled() {
    return enabled;
  }

  /**
   * Sets whether auditing is enabled.
   *
   * @param enabled {@code true} to enable
   */
  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  /**
   * Reports whether bodies are captured.
   *
   * @return {@code true} when captured
   */
  public boolean isCaptureBodies() {
    return captureBodies;
  }

  /**
   * Sets whether bodies are captured.
   *
   * @param captureBodies {@code true} to capture
   */
  public void setCaptureBodies(boolean captureBodies) {
    this.captureBodies = captureBodies;
  }

  /**
   * Reports whether headers are captured.
   *
   * @return {@code true} when captured
   */
  public boolean isCaptureHeaders() {
    return captureHeaders;
  }

  /**
   * Sets whether headers are captured.
   *
   * @param captureHeaders {@code true} to capture
   */
  public void setCaptureHeaders(boolean captureHeaders) {
    this.captureHeaders = captureHeaders;
  }

  /**
   * Reports the body size limit.
   *
   * @return the limit in characters
   */
  public int getMaxBodySize() {
    return maxBodySize;
  }

  /**
   * Sets the body size limit.
   *
   * @param maxBodySize the limit in characters
   */
  public void setMaxBodySize(int maxBodySize) {
    this.maxBodySize = maxBodySize;
  }

  /**
   * Reports the excluded paths.
   *
   * @return the patterns
   */
  public List<String> getExcludedPaths() {
    return excludedPaths;
  }

  /**
   * Sets the excluded paths.
   *
   * @param excludedPaths the patterns
   */
  public void setExcludedPaths(List<String> excludedPaths) {
    this.excludedPaths = excludedPaths;
  }

  /**
   * Reports whether outbound calls are captured.
   *
   * @return {@code true} when captured
   */
  public boolean isCaptureOutbound() {
    return captureOutbound;
  }

  /**
   * Sets whether outbound calls are captured.
   *
   * @param captureOutbound {@code true} to capture
   */
  public void setCaptureOutbound(boolean captureOutbound) {
    this.captureOutbound = captureOutbound;
  }
}
