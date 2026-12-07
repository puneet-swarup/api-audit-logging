package com.api.audit.verify;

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
    if (args == null || args.length != 1) {
      err.println("usage: api-audit-logging-verify <export.ndjson>");
      return BAD_INPUT;
    }
    Path path = Path.of(args[0]);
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

    out.println("OK: " + chained.size() + " records verified");
    if (!chained.isEmpty()) {
      out.println("head: " + chained.get(chained.size() - 1).getRecordHash());
    }
    out.println("source: " + path.toAbsolutePath());
    return OK;
  }
}
