package com.api.audit.storage.opensearch;

import com.api.audit.model.AuditLogRecord;
import com.api.audit.spi.AuditLogStore;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Writes audit records into OpenSearch through its bulk API.
 *
 * <p><b>Why REST and not a vendor client:</b> the bulk endpoint is stable across OpenSearch and
 * Elasticsearch, so a host that already runs either does not pull in a second, version-sensitive client
 * library. The payload is the record as JSON, so an index template can map it however the operator wants.
 *
 * <p><b>Why buffered:</b> one HTTP round trip per audit record would make the sink the slowest part of
 * every request path. Records are buffered and flushed when the batch fills, when {@link #flush()} is
 * called, and on close.
 *
 * <p><b>What happens when OpenSearch is down:</b> a failed flush is logged with the batch size and the
 * records are dropped — the store reports the failure to the caller, which the pipeline already treats as
 * a store failure. Silently retrying forever would turn an OpenSearch outage into an unbounded memory
 * leak, which is a worse failure for a library that must never take its host down.
 *
 * @author Puneet Swarup
 */
@Slf4j
public class OpenSearchAuditLogStore implements AuditLogStore, com.api.audit.spi.AuditFlushable, AutoCloseable {

  private static final DateTimeFormatter INDEX_DATE = DateTimeFormatter.ofPattern("yyyy.MM.dd");

  private static final ObjectMapper MAPPER =
      new ObjectMapper()
          .registerModule(new JavaTimeModule())
          .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

  private final RestClient client;
  private final String indexPrefix;
  private final int batchSize;
  private final Clock clock;
  private final List<AuditLogRecord> buffer = new ArrayList<>();

  /**
   * Creates the store.
   *
   * @param client the HTTP client pointed at the cluster
   * @param indexPrefix the index name prefix, for example {@code audit}
   * @param batchSize records buffered before an automatic flush
   * @param clock the clock used to name the daily index
   */
  public OpenSearchAuditLogStore(RestClient client, String indexPrefix, int batchSize, Clock clock) {
    this.client = client;
    this.indexPrefix = indexPrefix == null || indexPrefix.isBlank() ? "audit" : indexPrefix;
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
   * Sends everything buffered in one bulk request.
   *
   * @throws IllegalStateException when the cluster rejects the batch
   */
  @Override
  public synchronized void flush() {
    if (buffer.isEmpty()) {
      return;
    }
    List<AuditLogRecord> batch = new ArrayList<>(buffer);
    buffer.clear();
    String body = bulkBody(batch);
    String index = indexName();
    try {
      client
          .post()
          .uri("/{index}/_bulk", index)
          .contentType(MediaType.valueOf("application/x-ndjson"))
          .body(body.getBytes(StandardCharsets.UTF_8))
          .retrieve()
          .toBodilessEntity();
      log.debug("[AuditLog] indexed {} audit records into {}", batch.size(), index);
    } catch (RestClientException ex) {
      log.error(
          "[AuditLog] failed to index {} audit records into {}: {}",
          batch.size(),
          index,
          ex.getMessage());
      throw new IllegalStateException("OpenSearch bulk index failed: " + ex.getMessage(), ex);
    }
  }

  /**
   * Builds the newline-delimited bulk payload: an action line and the document for each record.
   *
   * @param records the batch
   * @return the NDJSON body
   */
  String bulkBody(List<AuditLogRecord> records) {
    StringBuilder body = new StringBuilder(records.size() * 512);
    for (AuditLogRecord record : records) {
      body.append("{\"index\":{}}\n");
      try {
        body.append(MAPPER.writeValueAsString(record)).append('\n');
      } catch (JsonProcessingException ex) {
        // A record that cannot be serialized must not take the batch with it.
        log.error("[AuditLog] skipping an unserializable audit record: {}", ex.getMessage());
      }
    }
    return body.toString();
  }

  /**
   * The daily index this batch belongs to.
   *
   * @return the index name, for example {@code audit-2026.12.06}
   */
  String indexName() {
    return indexPrefix + "-" + INDEX_DATE.format(LocalDate.now(clock));
  }

  /** Number of records waiting for a flush, for tests and diagnostics. */
  @Override
  public synchronized int buffered() {
    return buffer.size();
  }

  @Override
  public synchronized void close() {
    try {
      flush();
    } catch (RuntimeException ex) {
      log.warn("[AuditLog] final flush failed on close: {}", ex.getMessage());
    }
  }

  /**
   * Creates a store from configuration.
   *
   * @param client the HTTP client
   * @param indexPrefix the index prefix
   * @param batchSize the batch size
   * @return the store
   */
  public static OpenSearchAuditLogStore of(RestClient client, String indexPrefix, int batchSize) {
    return new OpenSearchAuditLogStore(client, indexPrefix, batchSize, Clock.systemUTC());
  }
}
