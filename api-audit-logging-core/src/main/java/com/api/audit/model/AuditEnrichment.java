package com.api.audit.model;

import java.util.Locale;

/**
 * Derives the normalized {@code actor}, {@code action}, {@code resource} and {@code outcome} fields.
 *
 * <p><b>Why derive rather than require:</b> the four fields are what a SIEM or an auditor asks first —
 * who, did what, to what, and did it work — but every source (inbound HTTP, outbound client, Spring
 * Security events) already knows these facts in its own shape. Deriving them once, centrally, means a
 * record is queryable the same way regardless of which module produced it, and a source that knows
 * better can set them explicitly.
 *
 * <p><b>A missing fact stays missing.</b> An absent value is left {@code null} rather than filled with a
 * sentinel: writing {@code anonymous} for a record whose source never captures identity would assert
 * something the library does not know, and an auditor could not then tell "the caller really was
 * unauthenticated" from "this module does not record identity".
 *
 * <p>An explicitly set value always wins; derivation only fills what is missing. Enrichment is
 * idempotent — running it twice changes nothing.
 *
 * @author Puneet Swarup
 */
public final class AuditEnrichment {

  private AuditEnrichment() {}

  /**
   * Fills the normalized fields on a record.
   *
   * @param record the record to enrich
   * @return an enriched copy, or the same instance when nothing was missing
   */
  public static AuditLogRecord enrich(AuditLogRecord record) {
    if (record == null) {
      return null;
    }
    String actor = hasText(record.getActor()) ? record.getActor() : record.getPrincipalName();
    String resource = hasText(record.getResource()) ? record.getResource() : record.getUrl();
    String action = hasText(record.getAction()) ? record.getAction() : record.getMethod();
    AuditOutcome outcome = record.getOutcome() == null ? deriveOutcome(record) : record.getOutcome();

    if (same(actor, record.getActor())
        && same(action, record.getAction())
        && same(resource, record.getResource())
        && outcome == record.getOutcome()) {
      return record;
    }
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
    String type = record.getType() == null ? "" : record.getType().toLowerCase(Locale.ROOT);
    if (type.endsWith("authz.denied")) {
      return AuditOutcome.DENIED;
    }
    if (hasText(record.getErrorType())) {
      return AuditOutcome.FAILURE;
    }
    Integer status = record.getHttpStatus();
    if (status == null) {
      return AuditOutcome.UNKNOWN;
    }
    return status >= 400 ? AuditOutcome.FAILURE : AuditOutcome.SUCCESS;
  }

  private static boolean same(String left, String right) {
    return left == null ? right == null : left.equals(right);
  }

  private static boolean hasText(String value) {
    return value != null && !value.isBlank();
  }
}
