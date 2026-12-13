package com.api.audit.storage.s3;

import com.api.audit.model.AuditLogRecord;
import com.api.audit.spi.AuditLogStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

/**
 * Archives audit records to S3 as newline-delimited JSON objects.
 *
 * <p><b>Why S3 and not another index:</b> OpenSearch answers "what happened in this trace"; S3 answers
 * "show me everything from March 2026" without keeping a cluster sized for the retention period. It is the
 * cheap, durable copy an auditor asks for, and it survives the application's database being replaced.
 *
 * <p><b>Object layout:</b> one object per batch, under a date and hour prefix
 * ({@code audit/2026/12/06/14/<uuid>.ndjson}). Hourly prefixes keep the object count sane while still
 * letting a partition-aware query engine prune.
 *
 * <p><b>Batching:</b> one PUT per record would be an S3 request per audit event. Records are buffered and
 * written when the batch fills, on {@link #flush()} and on close. A failed write is reported to the caller —
 * the pipeline records the store failure and carries on, and the alternative (retry forever) would turn an
 * S3 outage into an unbounded buffer.
 *
 * @author Puneet Swarup
 */
@Slf4j
public class S3AuditLogStore implements AuditLogStore, com.api.audit.spi.AuditFlushable, AutoCloseable {

  private static final DateTimeFormatter PREFIX_DATE = DateTimeFormatter.ofPattern("yyyy/MM/dd/HH");

  private static final ObjectMapper MAPPER =
      new ObjectMapper()
          .registerModule(new JavaTimeModule())
          .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

  private final S3Client client;
  private final String bucket;
  private final String prefix;
  private final int batchSize;
  private final Clock clock;
  private final List<AuditLogRecord> buffer = new ArrayList<>();

  /**
   * Creates the store.
   *
   * @param client the S3 client
   * @param bucket the bucket to write into
   * @param prefix the key prefix, for example {@code audit}
   * @param batchSize records buffered before an automatic write
   * @param clock the clock used to place objects under a date prefix
   */
  public S3AuditLogStore(S3Client client, String bucket, String prefix, int batchSize, Clock clock) {
    this.client = client;
    this.bucket = bucket;
    this.prefix = prefix == null || prefix.isBlank() ? "audit" : prefix;
    this.batchSize = batchSize < 1 ? 1 : batchSize;
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  @Override
  public synchronized void save(AuditLogRecord record) {
    if (record == null) {
      return;
    }
    buffer.add(record);
    if (buffer.size() >= batchSize) {
      flush();
    }
  }

  @Override
  public synchronized void saveAll(List<AuditLogRecord> records) {
    if (records == null || records.isEmpty()) {
      return;
    }
    buffer.addAll(records);
    if (buffer.size() >= batchSize) {
      flush();
    }
  }

  /**
   * Writes everything buffered as one object.
   *
   * @throws IllegalStateException when S3 rejects the write
   */
  @Override
  public synchronized void flush() {
    if (buffer.isEmpty()) {
      return;
    }
    List<AuditLogRecord> batch = new ArrayList<>(buffer);
    buffer.clear();
    String body = ndjson(batch);
    String key = objectKey();
    try {
      client.putObject(
          PutObjectRequest.builder()
              .bucket(bucket)
              .key(key)
              .contentType("application/x-ndjson")
              .build(),
          RequestBody.fromBytes(body.getBytes(StandardCharsets.UTF_8)));
      log.debug("[AuditLog] archived {} audit records to s3://{}/{}", batch.size(), bucket, key);
    } catch (RuntimeException ex) {
      log.error(
          "[AuditLog] failed to archive {} audit records to s3://{}/{}: {}",
          batch.size(),
          bucket,
          key,
          ex.getMessage());
      throw new IllegalStateException("S3 archive failed: " + ex.getMessage(), ex);
    }
  }

  /**
   * Builds the newline-delimited body for a batch.
   *
   * @param records the batch
   * @return the NDJSON body
   */
  String ndjson(List<AuditLogRecord> records) {
    StringBuilder body = new StringBuilder(records.size() * 512);
    for (AuditLogRecord record : records) {
      try {
        body.append(MAPPER.writeValueAsString(record)).append('\n');
      } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
        // One bad record must not lose the rest of the batch.
        log.error("[AuditLog] skipping an unserializable audit record: {}", ex.getMessage());
      }
    }
    return body.toString();
  }

  /**
   * The object key for the current batch: date/hour prefix plus a unique name.
   *
   * @return the key, for example {@code audit/2026/12/06/14/3f2a-....ndjson}
   */
  String objectKey() {
    String date = PREFIX_DATE.format(java.time.LocalDateTime.now(clock).atZone(ZoneOffset.UTC));
    return prefix + "/" + date + "/" + java.util.UUID.randomUUID() + ".ndjson";
  }

  /** Number of records waiting to be written. */
  @Override
  public synchronized int buffered() {
    return buffer.size();
  }

  @Override
  public synchronized void close() {
    try {
      flush();
    } catch (RuntimeException ex) {
      log.warn("[AuditLog] final S3 flush failed on close: {}", ex.getMessage());
    }
  }
}
