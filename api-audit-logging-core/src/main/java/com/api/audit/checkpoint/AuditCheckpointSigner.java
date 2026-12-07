package com.api.audit.checkpoint;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Optional;

/**
 * Signs and verifies {@link AuditCheckpoint}s with Ed25519.
 *
 * <p><b>Why Ed25519:</b> it is a single-curve signature scheme in the JDK since 15, so no dependency, no
 * parameter choices to get wrong, and small keys and signatures — a checkpoint fits in a log line.
 *
 * <p><b>Why the private key is not in the database:</b> a signature only proves something if the signer
 * cannot rewrite history. The key is supplied from configuration or a secret store; anyone who can read the
 * audit table but not the key can still verify, and cannot re-sign.
 *
 * <p>A signer is created with a private key; verification needs only the public key, so a verifier can run
 * on a machine that has no signing capability at all.
 *
 * @author Puneet Swarup
 */
public final class AuditCheckpointSigner {

  /** The algorithm name used in the checkpoint and in {@link Signature}. */
  public static final String ALGORITHM = "Ed25519";

  private final PrivateKey privateKey;
  private final PublicKey publicKey;
  private final String keyId;
  private final Clock clock;

  private AuditCheckpointSigner(
      PrivateKey privateKey, PublicKey publicKey, String keyId, Clock clock) {
    this.privateKey = privateKey;
    this.publicKey = publicKey;
    this.keyId = keyId == null || keyId.isBlank() ? "default" : keyId;
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  /**
   * Creates a signer from base64-encoded PKCS#8 private key material.
   *
   * @param base64PrivateKey the PKCS#8 key, base64 encoded
   * @param keyId the key identifier recorded in each checkpoint
   * @param clock the clock used for the checkpoint time
   * @return the signer
   * @throws IllegalArgumentException when the key cannot be read
   */
  public static AuditCheckpointSigner fromPrivateKey(
      String base64PrivateKey, String base64PublicKey, String keyId, Clock clock) {
    try {
      KeyFactory factory = KeyFactory.getInstance(ALGORITHM);
      PrivateKey privateKey =
          factory.generatePrivate(
              new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64PrivateKey.trim())));
      // The public half is supplied rather than derived: the JDK does not reliably expose it from an
      // EdEC private key, and a verifier needs it anyway.
      PublicKey publicKey =
          factory.generatePublic(
              new X509EncodedKeySpec(Base64.getDecoder().decode(base64PublicKey.trim())));
      return new AuditCheckpointSigner(privateKey, publicKey, keyId, clock);
    } catch (GeneralSecurityException | IllegalArgumentException ex) {
      throw new IllegalArgumentException("Cannot read the Ed25519 key pair: " + ex.getMessage(), ex);
    }
  }

  /**
   * Generates a key pair for a deployment, base64 encoded.
   *
   * <p>Run this once, keep the private key in a secret store and give the public key to whoever verifies.
   *
   * @return the generated pair
   */
  public static KeyPairBase64 generateKeyPair() {
    try {
      java.security.KeyPairGenerator generator =
          java.security.KeyPairGenerator.getInstance(ALGORITHM);
      java.security.KeyPair pair = generator.generateKeyPair();
      return new KeyPairBase64(
          Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()),
          Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()));
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("Cannot generate an Ed25519 key pair", ex);
    }
  }

  /**
   * A generated key pair, base64 encoded.
   *
   * @param privateKey PKCS#8 private key
   * @param publicKey X.509 public key
   */
  public record KeyPairBase64(String privateKey, String publicKey) {}

  /**
   * Creates a verifier-only instance from a base64-encoded X.509 public key.
   *
   * @param base64PublicKey the X.509 key, base64 encoded
   * @param clock unused, kept for symmetry
   * @return a signer that can verify but not sign
   * @throws IllegalArgumentException when the key cannot be read
   */
  public static AuditCheckpointSigner fromPublicKey(String base64PublicKey, Clock clock) {
    try {
      byte[] encoded = Base64.getDecoder().decode(base64PublicKey.trim());
      PublicKey publicKey =
          KeyFactory.getInstance(ALGORITHM).generatePublic(new X509EncodedKeySpec(encoded));
      return new AuditCheckpointSigner(null, publicKey, null, clock);
    } catch (GeneralSecurityException | IllegalArgumentException ex) {
      throw new IllegalArgumentException("Cannot read the Ed25519 public key: " + ex.getMessage(), ex);
    }
  }

  /**
   * Signs the current state of the trail.
   *
   * @param sequence the number of records written
   * @param headHash the chain head
   * @return the signed checkpoint
   */
  public AuditCheckpoint sign(long sequence, String headHash) {
    if (privateKey == null) {
      throw new IllegalStateException("This signer has no private key and cannot sign");
    }
    LocalDateTime createdAt = LocalDateTime.now(clock);
    byte[] payload = AuditCheckpoint.canonicalPayload(sequence, headHash, createdAt, keyId);
    try {
      Signature signature = Signature.getInstance(ALGORITHM);
      signature.initSign(privateKey);
      signature.update(payload);
      String encoded = Base64.getEncoder().encodeToString(signature.sign());
      return new AuditCheckpoint(sequence, headHash, createdAt, keyId, ALGORITHM, encoded);
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("Cannot sign the checkpoint: " + ex.getMessage(), ex);
    }
  }

  /**
   * Verifies a checkpoint's signature.
   *
   * @param checkpoint the checkpoint
   * @return empty when the signature is valid, otherwise the reason
   */
  public Optional<String> verify(AuditCheckpoint checkpoint) {
    if (checkpoint == null) {
      return Optional.of("no checkpoint supplied");
    }
    if (checkpoint.signature() == null || checkpoint.signature().isBlank()) {
      return Optional.of("checkpoint carries no signature");
    }
    if (!ALGORITHM.equals(checkpoint.algorithm())) {
      return Optional.of("unsupported checkpoint algorithm: " + checkpoint.algorithm());
    }
    byte[] payload =
        AuditCheckpoint.canonicalPayload(
            checkpoint.sequence(), checkpoint.headHash(), checkpoint.createdAt(), checkpoint.keyId());
    try {
      Signature signature = Signature.getInstance(ALGORITHM);
      signature.initVerify(publicKey);
      signature.update(payload);
      boolean valid = signature.verify(Base64.getDecoder().decode(checkpoint.signature()));
      return valid ? Optional.empty() : Optional.of("checkpoint signature does not match its content");
    } catch (GeneralSecurityException | IllegalArgumentException ex) {
      return Optional.of("cannot verify the checkpoint: " + ex.getMessage());
    }
  }

  /**
   * The base64 X.509 public key, so a verifier can be configured with it.
   *
   * @return the public key
   */
  public String publicKeyBase64() {
    return Base64.getEncoder().encodeToString(publicKey.getEncoded());
  }

  /**
   * Reports whether this instance can sign.
   *
   * @return {@code true} when a private key is present
   */
  public boolean canSign() {
    return privateKey != null;
  }

}
