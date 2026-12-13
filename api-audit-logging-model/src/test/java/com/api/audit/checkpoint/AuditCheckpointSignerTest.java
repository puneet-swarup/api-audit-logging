package com.api.audit.checkpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AuditCheckpointSignerTest {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-07T09:00:00Z"), ZoneOffset.UTC);
  private static final String HEAD = "a".repeat(64);

  private final AuditCheckpointSigner.KeyPairBase64 pair =
      AuditCheckpointSigner.generateKeyPair();

  private AuditCheckpointSigner signer() {
    return AuditCheckpointSigner.fromPrivateKey(pair.privateKey(), pair.publicKey(), "k1", CLOCK);
  }

  @Test
  @DisplayName("GIVEN a checkpoint WHEN signed and verified THEN the signature is valid")
  void signsAndVerifies() {
    AuditCheckpoint checkpoint = signer().sign(42, HEAD);

    assertThat(checkpoint.sequence()).isEqualTo(42);
    assertThat(checkpoint.headHash()).isEqualTo(HEAD);
    assertThat(checkpoint.keyId()).isEqualTo("k1");
    assertThat(checkpoint.algorithm()).isEqualTo("Ed25519");
    assertThat(signer().verify(checkpoint)).isEmpty();
  }

  @Test
  @DisplayName("GIVEN a checkpoint WHEN the count is changed THEN verification fails")
  void detectsACountChange() {
    AuditCheckpoint signed = signer().sign(42, HEAD);
    AuditCheckpoint tampered =
        new AuditCheckpoint(
            41, signed.headHash(), signed.createdAt(), signed.keyId(), signed.algorithm(),
            signed.signature());

    assertThat(signer().verify(tampered))
        .hasValueSatisfying(m -> assertThat(m).contains("does not match"));
  }

  @Test
  @DisplayName("GIVEN a checkpoint WHEN the head hash is changed THEN verification fails")
  void detectsAHeadChange() {
    AuditCheckpoint signed = signer().sign(42, HEAD);
    AuditCheckpoint tampered =
        new AuditCheckpoint(
            42, "b".repeat(64), signed.createdAt(), signed.keyId(), signed.algorithm(),
            signed.signature());

    assertThat(signer().verify(tampered)).isPresent();
  }

  @Test
  @DisplayName("GIVEN a checkpoint WHEN the key id is changed THEN verification fails")
  void detectsAKeyIdChange() {
    AuditCheckpoint signed = signer().sign(42, HEAD);
    AuditCheckpoint tampered =
        new AuditCheckpoint(
            42, HEAD, signed.createdAt(), "other-key", signed.algorithm(), signed.signature());

    assertThat(signer().verify(tampered)).isPresent();
  }

  @Test
  @DisplayName("GIVEN a different key pair WHEN verifying THEN the signature does not hold")
  void rejectsAForeignSignature() {
    AuditCheckpoint signed = signer().sign(42, HEAD);
    AuditCheckpointSigner other =
        AuditCheckpointSigner.fromPrivateKey(
            AuditCheckpointSigner.generateKeyPair().privateKey(),
            AuditCheckpointSigner.generateKeyPair().publicKey(),
            "k1",
            CLOCK);

    assertThat(other.verify(signed)).isPresent();
  }

  @Test
  @DisplayName("GIVEN a public-key-only verifier WHEN asked to sign THEN it refuses")
  void verifierCannotSign() {
    AuditCheckpointSigner verifier =
        AuditCheckpointSigner.fromPublicKey(pair.publicKey(), CLOCK);

    assertThat(verifier.canSign()).isFalse();
    assertThatThrownBy(() -> verifier.sign(1, HEAD))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("no private key");
  }

  @Test
  @DisplayName("GIVEN a public-key-only verifier WHEN checking a signature THEN it succeeds")
  void verifierVerifiesWithThePublicKey() {
    AuditCheckpoint signed = signer().sign(7, HEAD);
    AuditCheckpointSigner verifier =
        AuditCheckpointSigner.fromPublicKey(pair.publicKey(), CLOCK);

    assertThat(verifier.verify(signed)).isEmpty();
  }

  @Test
  @DisplayName("GIVEN a checkpoint with no signature WHEN verified THEN it is rejected")
  void rejectsAnUnsignedCheckpoint() {
    AuditCheckpoint unsigned =
        new AuditCheckpoint(1, HEAD, LocalDateTime.now(CLOCK), "k1", "Ed25519", null);

    assertThat(signer().verify(unsigned)).hasValueSatisfying(
        m -> assertThat(m).contains("no signature"));
  }

  @Test
  @DisplayName("GIVEN an unknown algorithm WHEN verified THEN it is rejected")
  void rejectsAnUnknownAlgorithm() {
    AuditCheckpoint signed = signer().sign(1, HEAD);
    AuditCheckpoint wrong =
        new AuditCheckpoint(
            signed.sequence(), signed.headHash(), signed.createdAt(), signed.keyId(), "SHA256withRSA",
            signed.signature());

    assertThat(signer().verify(wrong)).hasValueSatisfying(
        m -> assertThat(m).contains("unsupported"));
  }

  @Test
  @DisplayName("GIVEN malformed key material WHEN creating a signer THEN it fails clearly")
  void rejectsBadKeys() {
    assertThatThrownBy(() -> AuditCheckpointSigner.fromPrivateKey("not-a-key", "x", "k", CLOCK))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Ed25519");
  }
}
