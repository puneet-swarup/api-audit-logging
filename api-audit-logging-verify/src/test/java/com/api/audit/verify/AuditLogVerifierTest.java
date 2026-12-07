package com.api.audit.verify;

import static org.assertj.core.api.Assertions.assertThat;

import com.api.audit.model.AuditChain;
import com.api.audit.model.AuditLogRecord;
import com.api.audit.model.AuditOutcome;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AuditLogVerifierTest {

  private static final ObjectMapper MAPPER =
      new ObjectMapper()
          .registerModule(new JavaTimeModule())
          .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

  @TempDir Path tempDir;

  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final ByteArrayOutputStream err = new ByteArrayOutputStream();

  private List<AuditLogRecord> chain(int count) {
    List<AuditLogRecord> records = new ArrayList<>();
    String previous = AuditChain.GENESIS;
    for (int i = 0; i < count; i++) {
      AuditLogRecord base =
          AuditLogRecord.builder()
              .serviceName("orders")
              .type("INCOMING")
              .actor("alice")
              .action("GET")
              .resource("/orders/" + i)
              .outcome(AuditOutcome.SUCCESS)
              .correlationId("corr-" + i)
              .httpStatus(200)
              .timestamp(LocalDateTime.of(2026, 12, 7, 9, 0).plusSeconds(i))
              .build();
      AuditLogRecord chained = AuditChain.chain(base, previous);
      records.add(chained);
      previous = chained.getRecordHash();
    }
    return records;
  }

  private Path write(List<AuditLogRecord> records) throws Exception {
    StringBuilder body = new StringBuilder();
    for (AuditLogRecord record : records) {
      body.append(MAPPER.writeValueAsString(record)).append('\n');
    }
    Path file = tempDir.resolve("export.ndjson");
    Files.writeString(file, body.toString(), StandardCharsets.UTF_8);
    return file;
  }

  private int run(Path file) {
    return AuditLogVerifier.run(
        new String[] {file.toString()}, new PrintStream(out), new PrintStream(err));
  }

  @Test
  @DisplayName("GIVEN an intact export WHEN verified THEN it passes and reports the head hash")
  void verifiesAnIntactExport() throws Exception {
    List<AuditLogRecord> records = chain(3);
    Path file = write(records);

    int code = run(file);

    assertThat(code).isZero();
    assertThat(out.toString()).contains("OK: 3 records verified");
    assertThat(out.toString()).contains("head: " + records.get(2).getRecordHash());
  }

  @Test
  @DisplayName("GIVEN a tampered record WHEN verified THEN the exit code is 1 and the record is named")
  void detectsTampering() throws Exception {
    List<AuditLogRecord> records = chain(4);
    records.set(1, records.get(1).toBuilder().actor("mallory").build());
    Path file = write(records);

    int code = run(file);

    assertThat(code).isEqualTo(1);
    assertThat(out.toString()).contains("BROKEN").contains("record 1");
  }

  @Test
  @DisplayName("GIVEN a removed record WHEN verified THEN the break is reported")
  void detectsRemoval() throws Exception {
    List<AuditLogRecord> records = chain(4);
    records.remove(2);
    Path file = write(records);

    int code = run(file);

    assertThat(code).isEqualTo(1);
    assertThat(out.toString()).contains("does not link");
  }

  @Test
  @DisplayName("GIVEN a malformed line WHEN verified THEN the exit code is 2 and the line is named")
  void rejectsMalformedInput() throws Exception {
    Path file = tempDir.resolve("broken.ndjson");
    Files.writeString(file, "{\"serviceName\":\"orders\"}\nnot json\n", StandardCharsets.UTF_8);

    int code = run(file);

    assertThat(code).isEqualTo(2);
    assertThat(err.toString()).contains("line 2");
  }

  @Test
  @DisplayName("GIVEN an empty export WHEN verified THEN the exit code is 2")
  void rejectsAnEmptyExport() throws Exception {
    Path file = tempDir.resolve("empty.ndjson");
    Files.writeString(file, "\n\n", StandardCharsets.UTF_8);

    assertThat(run(file)).isEqualTo(2);
    assertThat(err.toString()).contains("no records");
  }

  @Test
  @DisplayName("GIVEN no argument WHEN run THEN the usage is printed and the exit code is 2")
  void printsUsage() {
    int code =
        AuditLogVerifier.run(new String[] {}, new PrintStream(out), new PrintStream(err));

    assertThat(code).isEqualTo(2);
    assertThat(err.toString()).contains("usage:");
  }

  @Test
  @DisplayName("GIVEN a missing file WHEN verified THEN the exit code is 2")
  void rejectsAMissingFile() {
    int code = run(tempDir.resolve("nope.ndjson"));

    assertThat(code).isEqualTo(2);
    assertThat(err.toString()).contains("cannot read");
  }

  @Test
  @DisplayName("GIVEN records from before the chain existed WHEN verified THEN they are counted separately")
  void toleratesUnchainedRecords() throws Exception {
    AuditLogRecord legacy =
        AuditLogRecord.builder()
            .serviceName("orders")
            .type("INCOMING")
            .timestamp(LocalDateTime.of(2026, 12, 7, 9, 0))
            .build();
    List<AuditLogRecord> records = new ArrayList<>(chain(2));
    records.add(0, legacy);
    Path file = write(records);

    int code = run(file);

    assertThat(code).isZero();
    assertThat(out.toString()).contains("1 of 3 records carry no hash");
  }

  private Path writeCheckpoint(
      com.api.audit.checkpoint.AuditCheckpoint checkpoint) throws Exception {
    Path file = tempDir.resolve("checkpoint.json");
    Files.writeString(file, MAPPER.writeValueAsString(checkpoint), StandardCharsets.UTF_8);
    return file;
  }

  @Test
  @DisplayName("GIVEN a matching signed checkpoint WHEN verified THEN both are reported as valid")
  void verifiesAgainstASignedCheckpoint() throws Exception {
    List<AuditLogRecord> records = chain(3);
    Path export = write(records);
    var pair = com.api.audit.checkpoint.AuditCheckpointSigner.generateKeyPair();
    var signer =
        com.api.audit.checkpoint.AuditCheckpointSigner.fromPrivateKey(
            pair.privateKey(), pair.publicKey(), "k1", java.time.Clock.systemUTC());
    Path checkpoint = writeCheckpoint(signer.sign(3, records.get(2).getRecordHash()));

    int code =
        AuditLogVerifier.run(
            new String[] {
              export.toString(), "--checkpoint", checkpoint.toString(), "--public-key",
              pair.publicKey()
            },
            new PrintStream(out),
            new PrintStream(err));

    assertThat(code).isZero();
    assertThat(out.toString()).contains("signature verified");
  }

  @Test
  @DisplayName("GIVEN a truncated trail WHEN checked against a checkpoint THEN it is reported")
  void detectsTruncation() throws Exception {
    List<AuditLogRecord> records = chain(4);
    var pair = com.api.audit.checkpoint.AuditCheckpointSigner.generateKeyPair();
    var signer =
        com.api.audit.checkpoint.AuditCheckpointSigner.fromPrivateKey(
            pair.privateKey(), pair.publicKey(), "k1", java.time.Clock.systemUTC());
    // The checkpoint was taken when four records existed; the export now holds three.
    Path checkpoint = writeCheckpoint(signer.sign(4, records.get(3).getRecordHash()));
    Path export = write(records.subList(0, 3));

    int code =
        AuditLogVerifier.run(
            new String[] {
              export.toString(), "--checkpoint", checkpoint.toString(), "--public-key",
              pair.publicKey()
            },
            new PrintStream(out),
            new PrintStream(err));

    assertThat(code).isEqualTo(1);
    assertThat(out.toString()).contains("TRUNCATED").contains("4").contains("3");
  }

  @Test
  @DisplayName("GIVEN a checkpoint with a broken signature WHEN checked THEN it is reported")
  void detectsAForgedCheckpoint() throws Exception {
    List<AuditLogRecord> records = chain(2);
    Path export = write(records);
    var pair = com.api.audit.checkpoint.AuditCheckpointSigner.generateKeyPair();
    var signer =
        com.api.audit.checkpoint.AuditCheckpointSigner.fromPrivateKey(
            pair.privateKey(), pair.publicKey(), "k1", java.time.Clock.systemUTC());
    var signed = signer.sign(2, records.get(1).getRecordHash());
    Path checkpoint =
        writeCheckpoint(signed.withSignature(java.util.Base64.getEncoder().encodeToString(new byte[64])));

    int code =
        AuditLogVerifier.run(
            new String[] {
              export.toString(), "--checkpoint", checkpoint.toString(), "--public-key",
              pair.publicKey()
            },
            new PrintStream(out),
            new PrintStream(err));

    assertThat(code).isEqualTo(1);
    assertThat(out.toString()).contains("checkpoint");
  }

  @Test
  @DisplayName("GIVEN a checkpoint without a public key WHEN checked THEN the content still matches")
  void checkpointWithoutKeyChecksContentOnly() throws Exception {
    List<AuditLogRecord> records = chain(2);
    Path export = write(records);
    var pair = com.api.audit.checkpoint.AuditCheckpointSigner.generateKeyPair();
    var signer =
        com.api.audit.checkpoint.AuditCheckpointSigner.fromPrivateKey(
            pair.privateKey(), pair.publicKey(), "k1", java.time.Clock.systemUTC());
    Path checkpoint = writeCheckpoint(signer.sign(2, records.get(1).getRecordHash()));

    int code =
        AuditLogVerifier.run(
            new String[] {export.toString(), "--checkpoint", checkpoint.toString()},
            new PrintStream(out),
            new PrintStream(err));

    assertThat(code).isZero();
    assertThat(out.toString()).contains("signature not checked");
  }
}
