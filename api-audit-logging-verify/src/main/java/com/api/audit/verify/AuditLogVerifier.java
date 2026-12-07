package com.api.audit.verify;

import com.api.audit.checkpoint.AuditCheckpoint;
import com.api.audit.checkpoint.AuditCheckpointSigner;
import com.api.audit.model.AuditChain;
import com.api.audit.model.AuditLogRecord;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Command-line verifier for an exported audit trail.
 *
 * <p><b>Why a CLI:</b> the library proves a chain is intact only through {@code AuditChain.verify}, which
 * needs code. An auditor, or a reviewer who has just been handed an NDJSON export, does not write Java.
 * This takes the export and prints a verdict, so the integrity claim is checkable by the person who has to
 * rely on it.
 *
 * <p>Exit codes are meant for a script: {@code 0} verified, {@code 1} the chain is broken, {@code 2} the
 * input could not be read or parsed. Silence is never success.
 *
 * @author Puneet Swarup
 */
public final class AuditLogVerifier {

  private static final int OK = 0;
  private static final int BROKEN = 1;
  private static final int BAD_INPUT = 2;

  private static final ObjectMapper MAPPER =
      new ObjectMapper()
          .registerModule(new JavaTimeModule())
          .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

  private AuditLogVerifier() {}

  /**
   * Runs the verifier.
   *
   * @param args one argument: the path of an NDJSON export
   */
  public static void main(String[] args) {
    System.exit(run(args, System.out, System.err));
  }

  /**
   * Runs the verifier and returns the exit code, so it can be tested without exiting the JVM.
   *
   * @param args the command line
   * @param out the stream for the verdict
   * @param err the stream for errors
   * @return the exit code
   */
  static int run(String[] args, PrintStream out, PrintStream err) {
    if (args == null || args.length == 0 || args.length > 5) {
      err.println(
          "usage: api-audit-logging-verify <export.ndjson>"
              + " [--checkpoint <checkpoint.json>] [--public-key <base64>]");
      return BAD_INPUT;
    }
    Path path = Path.of(args[0]);
    Path checkpointPath = null;
    String publicKey = null;
    for (int i = 1; i < args.length; i++) {
      switch (args[i]) {
        case "--checkpoint" -> {
          if (++i >= args.length) {
            err.println("--checkpoint needs a file");
            return BAD_INPUT;
          }
          checkpointPath = Path.of(args[i]);
        }
        case "--public-key" -> {
          if (++i >= args.length) {
            err.println("--public-key needs a value");
            return BAD_INPUT;
          }
          publicKey = args[i];
        }
        default -> {
          err.println("unknown option: " + args[i]);
          return BAD_INPUT;
        }
      }
    }
    if (!Files.isReadable(path)) {
      err.println("cannot read " + path);
      return BAD_INPUT;
    }

    List<AuditLogRecord> records = new ArrayList<>();
    int lineNumber = 0;
    try {
      for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
        lineNumber++;
        if (line.isBlank()) {
          continue;
        }
        try {
          records.add(MAPPER.readValue(line, AuditLogRecord.class));
        } catch (IOException ex) {
          err.println("line " + lineNumber + " is not a valid audit record: " + ex.getMessage());
          return BAD_INPUT;
        }
      }
    } catch (IOException ex) {
      err.println("cannot read " + path + ": " + ex.getMessage());
      return BAD_INPUT;
    }

    if (records.isEmpty()) {
      err.println("no records found in " + path);
      return BAD_INPUT;
    }

    // A record written before the chain existed has no hash; verifying those as a chain would report a
    // break that is not tampering, so they are counted and reported separately.
    List<AuditLogRecord> chained = records.stream().filter(r -> r.getRecordHash() != null).toList();
    int unchained = records.size() - chained.size();
    if (unchained > 0) {
      out.println(
          unchained
              + " of "
              + records.size()
              + " records carry no hash (written before the chain existed); verifying the rest");
    }

    var problem = AuditChain.verify(chained);
    if (problem.isPresent()) {
      out.println("BROKEN: " + problem.get());
      out.println("checked " + chained.size() + " records from " + path);
      return BROKEN;
    }

    String head = chained.isEmpty() ? null : chained.get(chained.size() - 1).getRecordHash();
    out.println("OK: " + chained.size() + " records verified");
    if (head != null) {
      out.println("head: " + head);
    }
    out.println("source: " + path.toAbsolutePath());

    if (checkpointPath != null) {
      return checkAgainstCheckpoint(checkpointPath, publicKey, chained.size(), head, out, err);
    }
    return OK;
  }

  /**
   * Checks the trail against a signed checkpoint: the count and head must match, and the signature must be
   * valid. This is what catches truncation, which a chain alone cannot.
   */
  private static int checkAgainstCheckpoint(
      Path checkpointPath,
      String publicKey,
      int recordCount,
      String head,
      PrintStream out,
      PrintStream err) {
    AuditCheckpoint checkpoint;
    try {
      checkpoint = MAPPER.readValue(Files.readString(checkpointPath), AuditCheckpoint.class);
    } catch (IOException ex) {
      err.println("cannot read checkpoint " + checkpointPath + ": " + ex.getMessage());
      return BAD_INPUT;
    }

    if (checkpoint.sequence() != recordCount) {
      out.println(
          "TRUNCATED: the checkpoint records "
              + checkpoint.sequence()
              + " records, the export holds "
              + recordCount);
      return BROKEN;
    }
    if (head != null && !head.equals(checkpoint.headHash())) {
      out.println(
          "TRUNCATED: the export head "
              + head
              + " does not match the checkpoint head "
              + checkpoint.headHash());
      return BROKEN;
    }
    if (publicKey == null) {
      out.println("checkpoint: content matches (no public key supplied, signature not checked)");
      return OK;
    }
    var signatureProblem =
        AuditCheckpointSigner.fromPublicKey(publicKey, java.time.Clock.systemUTC())
            .verify(checkpoint);
    if (signatureProblem.isPresent()) {
      out.println("BROKEN: checkpoint " + signatureProblem.get());
      return BROKEN;
    }
    out.println("checkpoint: signature verified, trail matches checkpoint " + checkpoint.sequence());
    return OK;
  }
}
