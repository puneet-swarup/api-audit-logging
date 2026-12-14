package com.api.audit.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.api.audit.event.ApiLogEvent;
import com.api.audit.model.AuditLogRecord;
import com.api.audit.model.AuditOutcome;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class MessageAuditTest {

  private final List<AuditLogRecord> published = new ArrayList<>();

  @BeforeEach
  void setUp() {
    published.clear();
  }

  private MessageAudit audit(String topic, String payload, String messageId, int maxBodySize) {
    return new MessageAudit(
        event -> published.add(((ApiLogEvent) event).record()),
        "orders",
        topic,
        payload,
        messageId,
        maxBodySize);
  }

  @Test
  @DisplayName("GIVEN a handled message WHEN success is called THEN one record is published")
  void recordsSuccess() {
    audit("orders", "{\"id\":1}", "msg-1", 0).success();

    assertThat(published).hasSize(1);
    AuditLogRecord record = published.get(0);
    assertThat(record.getType()).isEqualTo("MESSAGE_CONSUMED");
    assertThat(record.getServiceName()).isEqualTo("orders");
    assertThat(record.getAction()).isEqualTo("CONSUME");
    assertThat(record.getResource()).isEqualTo("orders");
    assertThat(record.getOutcome()).isEqualTo(AuditOutcome.SUCCESS);
    assertThat(record.getTags())
        .containsEntry("topic", "orders")
        .containsEntry("messageId", "msg-1")
        .containsEntry("source", "messaging");
  }

  @Test
  @DisplayName("GIVEN a failing listener WHEN failure is called THEN the error is recorded")
  void recordsFailure() {
    audit("orders", "{}", null, 0).failure(new IllegalStateException("bad payload"));

    AuditLogRecord record = published.get(0);
    assertThat(record.getType()).isEqualTo("MESSAGE_CONSUMED_ERROR");
    assertThat(record.getOutcome()).isEqualTo(AuditOutcome.FAILURE);
    assertThat(record.getErrorType()).isEqualTo("java.lang.IllegalStateException");
    assertThat(record.getErrorMessage()).isEqualTo("bad payload");
  }

  @Test
  @DisplayName("GIVEN a payload with a PAN WHEN recorded THEN the value is masked")
  void masksThePayload() {
    audit("orders", "card holder ABCDE1234F", null, 0).success();

    assertThat(published.get(0).getRequestBody())
        .contains("[MASKED:PAN]")
        .doesNotContain("ABCDE1234F");
  }

  @Test
  @DisplayName("GIVEN a long payload WHEN recorded THEN it is truncated with a marker")
  void truncatesLongPayloads() {
    audit("orders", "x".repeat(100), null, 10).success();

    assertThat(published.get(0).getRequestBody()).contains("TRUNCATED");
  }

  @Test
  @DisplayName("GIVEN extra tags WHEN recorded THEN they are carried")
  void carriesTags() {
    audit("orders", "{}", null, 0).tag("consumerGroup", "orders-cg").success();

    assertThat(published.get(0).getTags()).containsEntry("consumerGroup", "orders-cg");
  }

  @Test
  @DisplayName("GIVEN a null payload WHEN recorded THEN no body is stored")
  void toleratesNoPayload() {
    audit("orders", null, null, 0).success();

    assertThat(published.get(0).getRequestBody()).isNull();
    assertThat(published.get(0).getTags()).doesNotContainKey("messageId");
  }

  @Test
  @DisplayName("GIVEN a listener that calls both WHEN recorded THEN two records are published")
  void publishesPerCall() {
    MessageAudit audit = audit("orders", "{}", null, 0);

    audit.success();
    audit.failure(new IllegalStateException("late"));

    assertThat(published).hasSize(2);
  }
}
