package com.api.audit.model;

/**
 * The outcome of the audited action, normalized so a SIEM query does not have to interpret status
 * codes and error types per source.
 *
 * @author Puneet Swarup
 */
public enum AuditOutcome {

  /** The action completed and the caller got what they asked for. */
  SUCCESS,

  /** The action failed — an error status, an exception, or a rejected authentication. */
  FAILURE,

  /** The caller was authenticated but not allowed to do it. */
  DENIED,

  /** Nothing in the record establishes the outcome. */
  UNKNOWN
}
