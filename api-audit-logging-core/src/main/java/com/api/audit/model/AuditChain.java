package com.api.audit.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Optional;

/**
 * Links records into a hash chain so a later reader can prove none of them was altered or removed.
 *
 * <p><b>Why:</b> an audit log that can be edited after the fact is not evidence. Each record carries the
 * hash of its own content mixed with the previous record's hash, so changing one record breaks every
 * record after it, and deleting one breaks the link. Anyone holding the records can recompute the chain
 * without trusting the database, the application or this library.
 *
 * <p><b>What it does not do:</b> a chain proves that the <em>sequence</em> is intact. It cannot prove that
 * the newest records were never truncated — a reader who keeps a copy of the latest hash can, and that is
 * the recommended practice. Nor does it hide the content: masking does that, before hashing.
 *
 * <p>The digest covers the fields that matter for an audit and is stable across runs: no timestamps of
 * hashing, no JVM-dependent formatting, and nulls encoded explicitly so two absent fields cannot collide
 * with an empty string.
 *
 * @author Puneet Swarup
 */
public final class AuditChain {

  /** The hash a record carries when it is the first in a chain. */
  public static final String GENESIS = "0000000000000000000000000000000000000000000000000000000000000000";

  private AuditChain() {}

  /**
   * Computes the hash of a record, chained to its predecessor.
   *
   * @param record the record; its own {@code recordHash} and {@code previousHash} are ignored
   * @param previousHash the hash of the previous record, or {@link #GENESIS} for the first
   * @return the 64-character lowercase hex digest
   */
  public static String hash(AuditLogRecord record, String previousHash) {
    String previous = previousHash == null || previousHash.isBlank() ? GENESIS : previousHash;
    StringBuilder canonical = new StringBuilder(512);
    append(canonical, previous);
    append(canonical, record.getSchemaVersion() == 0 ? null : String.valueOf(record.getSchemaVersion()));
    append(canonical, record.getServiceName());
    append(canonical, record.getType());
    append(canonical, record.getActor());
    append(canonical, record.getAction());
    append(canonical, record.getResource());
    append(canonical, record.getOutcome() == null ? null : record.getOutcome().name());
    append(canonical, record.getMethod());
    append(canonical, record.getUrl());
    append(canonical, record.getQueryString());
    append(canonical, record.getHttpStatus() == null ? null : String.valueOf(record.getHttpStatus()));
    append(canonical, String.valueOf(record.getDuration()));
    append(canonical, record.getCorrelationId());
    append(canonical, record.getTraceId());
    append(canonical, record.getSpanId());
    append(canonical, record.getParentSpanId());
    append(canonical, record.getClientIp());
    append(canonical, record.getPrincipalName());
    append(canonical, record.getErrorType());
    append(canonical, record.getErrorMessage());
    append(canonical, record.getTimestamp() == null ? null : record.getTimestamp().toString());
    append(canonical, canonicalTags(record.getTags()));
    return sha256(canonical.toString());
  }

  /**
   * Returns a copy of the record with its chain fields filled in.
   *
   * @param record the record
   * @param previousHash the hash of the previous record, or {@link #GENESIS}
   * @return the chained record
   */
  public static AuditLogRecord chain(AuditLogRecord record, String previousHash) {
    String previous = previousHash == null || previousHash.isBlank() ? GENESIS : previousHash;
    return record.toBuilder()
        .previousHash(previous)
        .recordHash(hash(record, previous))
        .build();
  }

  /**
   * Verifies a sequence of records.
   *
   * @param records the records in the order they were written
   * @return the first problem found, or empty when the chain is intact
   */
  public static Optional<String> verify(List<AuditLogRecord> records) {
    if (records == null || records.isEmpty()) {
      return Optional.empty();
    }
    String previous = null;
    for (int i = 0; i < records.size(); i++) {
      AuditLogRecord record = records.get(i);
      if (previous != null) {
        String expectedLink = record.getPreviousHash();
        if (expectedLink == null || !expectedLink.equals(previous)) {
          return Optional.of(
              "record " + i + " does not link to its predecessor: broken or removed record");
        }
      }
      String expected = hash(record, record.getPreviousHash());
      if (!expected.equals(record.getRecordHash())) {
        return Optional.of("record " + i + " has been altered since it was written");
      }
      previous = record.getRecordHash();
    }
    return Optional.empty();
  }

  private static String canonicalTags(java.util.Map<String, String> tags) {
    if (tags == null || tags.isEmpty()) {
      return null;
    }
    java.util.TreeMap<String, String> sorted = new java.util.TreeMap<>(tags);
    StringBuilder out = new StringBuilder();
    sorted.forEach(
        (key, value) -> out.append(key).append('=').append(value == null ? "" : value).append(';'));
    return out.toString();
  }

  private static void append(StringBuilder out, String value) {
    // Length-prefixed so "a" + "bc" cannot collide with "ab" + "c".
    if (value == null) {
      out.append("-1:");
      return;
    }
    out.append(value.length()).append(':').append(value).append('|');
  }

  private static String sha256(String value) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
      StringBuilder hex = new StringBuilder(hash.length * 2);
      for (byte b : hash) {
        hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
      }
      return hex.toString();
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 is required by the JLS but is missing", ex);
    }
  }
}
