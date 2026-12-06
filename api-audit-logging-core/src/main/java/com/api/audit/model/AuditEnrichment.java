package com.api.audit.model;

import org.springframework.util.StringUtils;

/**
 * Derives the normalized {@code actor}, {@code action}, {@code resource} and {@code outcome} fields.
 *
 * <p><b>Why derive rather than require:</b> the four fields are what a SIEM or an auditor asks first —
 * who, did what, to what, and did it work — but every source (inbound HTTP, outbound client, Spring
 * Security events) already knows these facts in its own shape. Deriving them once, centrally, means a
 * record is queryable the same way regardless of which module produced it, and a source that knows
 * better can set them explicitly.
 *
 * <p>An explicitly set value always wins; derivation only fills what is missing.
 *
 * @author Puneet Swarup
 */
public final class AuditEnrichment {

  private static final String ANONYMOUS = "anonymous";

  private AuditEnrichment() {}

  /**
   * Fills the normalized fields on a record.
   *
   * @param record the record to enrich
   * @return the enriched record, or the same instance when nothing was missing
   */
  public static AuditLogRecord enrich(AuditLogRecord record) {
    if (record == null) {
      return null;
    }
    String actor = firstNonBlank(record.getActor(), record.getPrincipalName(), ANONYMOUS);
    String resource = firstNonBlank(record.getResource(), record.getUrl(), record.getType());
    String action = firstNonBlank(record.getAction(), record.getMethod(), record.getType());
    AuditOutcome outcome = record.getOutcome() == null ? deriveOutcome(record) : record.getOutcome();

    return record.toBuilder()
        .actor(actor)
        .action(action)
        .resource(resource)
        .outcome(outcome)
        .build();
  }

  /**
   * Derives the outcome from what the record already carries.
   *
   * @param record the record
   * @return the outcome, never {@code null}
   */
  public static AuditOutcome deriveOutcome(AuditLogRecord record) {
    String type = record.getType() == null ? "" : record.getType();
    if (type.endsWith("authz.denied")) {
      return AuditOutcome.DENIED;
    }
    if (record.getErrorType() != null && !record.getErrorType().isBlank()) {
      return AuditOutcome.FAILURE;
    }
    Integer status = record.getHttpStatus();
    if (status == null) {
      return AuditOutcome.UNKNOWN;
    }
    if (status >= 400) {
      return AuditOutcome.FAILURE;
    }
    return AuditOutcome.SUCCESS;
  }

  private static String firstNonBlank(String... candidates) {
    for (String candidate : candidates) {
      if (StringUtils.hasText(candidate)) {
        return candidate;
      }
    }
    return null;
  }
}
