package com.api.audit.health;

import java.util.Map;

/**
 * A snapshot of the audit pipeline's state, for a health endpoint.
 *
 * <p>Kept as a plain record so the core module does not depend on Actuator: the auto-configuration maps it to
 * a health indicator when Actuator is present.
 *
 * @param store the store class handling records
 * @param buffered records waiting to be written by a buffered sink
 * @param healthy whether the pipeline looks able to write
 * @param detail a short explanation when it does not
 * @author Puneet Swarup
 */
public record AuditLogHealth(String store, int buffered, boolean healthy, String detail) {

  /**
   * Converts to the map shape an Actuator health response expects.
   *
   * @return the detail map
   */
  public Map<String, Object> toDetails() {
    return Map.of(
        "store", store == null ? "none" : store,
        "buffered", buffered,
        "detail", detail == null ? "" : detail);
  }
}
