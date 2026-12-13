package com.api.audit.checkpoint;

import java.time.LocalDateTime;

/**
 * A signed statement about the trail at a point in time.
 *
 * <p><b>Why a checkpoint exists:</b> the hash chain proves that no record was altered or removed from the
 * <em>middle</em> of the trail. It cannot prove that the newest records were never deleted — a truncation
 * leaves a shorter chain that verifies perfectly. A checkpoint records "at this moment the head was H and
 * the trail held N records", signed with a key the application does not hold the private half of in the
 * database. Deleting records after a checkpoint then contradicts the checkpoint, and the contradiction is
 * detectable by anyone holding the checkpoint.
 *
 * <p>The checkpoint is deliberately small: a count, a head hash, a time and a key id. Everything else can be
 * recomputed from the records themselves.
 *
 * @param sequence the number of records the trail held when the checkpoint was taken
 * @param headHash the chain hash of the newest record at that moment
 * @param createdAt when the checkpoint was taken
 * @param keyId identifies the signing key, so a rotated key does not invalidate old checkpoints
 * @param algorithm the signature algorithm, for example {@code Ed25519}
 * @param signature the signature over the canonical form of the fields above
 * @author Puneet Swarup
 */
public record AuditCheckpoint(
    long sequence,
    String headHash,
    LocalDateTime createdAt,
    String keyId,
    String algorithm,
    String signature) {

  /**
   * The exact bytes that are signed and verified.
   *
   * <p>Built here, once, so signing and verification cannot disagree about what was covered — a class of
   * bug that makes a signature verify against content it does not actually protect.
   *
   * @param sequence the record count
   * @param headHash the chain head
   * @param createdAt the time
   * @param keyId the key identifier
   * @return the canonical payload
   */
  public static byte[] canonicalPayload(
      long sequence, String headHash, LocalDateTime createdAt, String keyId) {
    String payload =
        "v1\n"
            + "sequence="
            + sequence
            + "\nhead="
            + headHash
            + "\ncreated="
            + createdAt
            + "\nkey="
            + keyId
            + "\n";
    return payload.getBytes(java.nio.charset.StandardCharsets.UTF_8);
  }

  /**
   * Returns a copy with the signature filled in.
   *
   * @param signedSignature the signature
   * @return the signed checkpoint
   */
  public AuditCheckpoint withSignature(String signedSignature) {
    return new AuditCheckpoint(sequence, headHash, createdAt, keyId, algorithm, signedSignature);
  }
}
