package com.api.audit.storage.s3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.api.audit.model.AuditLogRecord;
import com.api.audit.model.AuditOutcome;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;

/**
 * Tests the S3 sink without a bucket: the SDK client is a stub that records what it was asked to write, so
 * the assertions are about the object key, the body and the failure path rather than about S3 itself.
 *
 * @author Puneet Swarup
 */
class S3AuditLogStoreTest {

  private final List<PutObjectRequest> requests = new ArrayList<>();
  private final List<String> bodies = new ArrayList<>();
  private volatile boolean fail;

  private final S3Client client =
      (S3Client)
          java.lang.reflect.Proxy.newProxyInstance(
              getClass().getClassLoader(),
              new Class<?>[] {S3Client.class},
              (proxy, method, args) -> {
                if ("putObject".equals(method.getName())) {
                  if (fail) {
                    throw new IllegalStateException("bucket unavailable");
                  }
                  requests.add((PutObjectRequest) args[0]);
                  bodies.add(new String(((RequestBody) args[1]).contentStreamProvider()
                      .newStream().readAllBytes(), StandardCharsets.UTF_8));
                  return PutObjectResponse.builder().build();
                }
                if ("close".equals(method.getName())) {
                  return null;
                }
                return null;
              });

  private S3AuditLogStore store(int batchSize) {
    return new S3AuditLogStore(
        client, "audit-bucket", "audit", batchSize,
        Clock.fixed(Instant.parse("2026-12-06T14:30:00Z"), ZoneOffset.UTC));
  }

  private AuditLogRecord record(String correlationId) {
    return AuditLogRecord.builder()
        .serviceName("orders")
        .type("INCOMING")
        .actor("alice")
        .action("GET")
        .resource("/orders/42")
        .outcome(AuditOutcome.SUCCESS)
        .correlationId(correlationId)
        .httpStatus(200)
        .timestamp(LocalDateTime.of(2026, 12, 6, 14, 30))
        .build();
  }

  @Test
  @DisplayName("GIVEN a full batch WHEN saved THEN one object is written with NDJSON")
  void writesOneObjectPerBatch() {
    S3AuditLogStore store = store(2);

    store.save(record("corr-1"));
    assertThat(bodies).isEmpty();

    store.save(record("corr-2"));

    assertThat(bodies).hasSize(1);
    assertThat(bodies.get(0).lines().count()).isEqualTo(2);
    assertThat(bodies.get(0)).contains("corr-1").contains("corr-2");
  }

  @Test
  @DisplayName("GIVEN the clock WHEN an object is written THEN the key is dated and unique")
  void keyIsDated() {
    S3AuditLogStore store = store(1);

    store.save(record("corr-1"));

    String key = requests.get(0).key();
    assertThat(key).startsWith("audit/2026/12/06/14/").endsWith(".ndjson");
    assertThat(requests.get(0).bucket()).isEqualTo("audit-bucket");
    assertThat(requests.get(0).contentType()).isEqualTo("application/x-ndjson");
  }

  @Test
  @DisplayName("GIVEN buffered records WHEN flushed THEN they are written and the buffer empties")
  void explicitFlush() {
    S3AuditLogStore store = store(100);
    store.save(record("corr-1"));
    assertThat(store.buffered()).isEqualTo(1);

    store.flush();

    assertThat(store.buffered()).isZero();
    assertThat(bodies).hasSize(1);
  }

  @Test
  @DisplayName("GIVEN nothing buffered WHEN flushed THEN no request is made")
  void emptyFlushIsANoOp() {
    store(10).flush();

    assertThat(bodies).isEmpty();
  }

  @Test
  @DisplayName("GIVEN a batch WHEN saveAll is used THEN all records go into one object")
  void saveAllWritesOneObject() {
    S3AuditLogStore store = store(10);

    store.saveAll(List.of(record("a"), record("b"), record("c")));
    store.flush();

    assertThat(bodies).hasSize(1);
    assertThat(bodies.get(0).lines().count()).isEqualTo(3);
  }

  @Test
  @DisplayName("GIVEN S3 rejects the write WHEN flushing THEN the failure is reported")
  void failureIsReported() {
    fail = true;
    S3AuditLogStore store = store(1);

    assertThatThrownBy(() -> store.save(record("corr-1")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("S3 archive failed");
  }

  @Test
  @DisplayName("GIVEN a record WHEN archived THEN the normalized and chain fields are in the body")
  void bodyCarriesTheWholeRecord() {
    S3AuditLogStore store = store(1);

    store.save(record("corr-1").toBuilder().recordHash("a".repeat(64)).build());

    assertThat(bodies.get(0))
        .contains("\"actor\":\"alice\"")
        .contains("\"outcome\":\"SUCCESS\"")
        .contains("\"recordHash\":\"aaaa");
  }

  @Test
  @DisplayName("GIVEN a null record WHEN saved THEN nothing is written")
  void nullIsIgnored() {
    S3AuditLogStore store = store(1);

    store.save(null);

    assertThat(bodies).isEmpty();
    assertThat(store.buffered()).isZero();
  }
}
