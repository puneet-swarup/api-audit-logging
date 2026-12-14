package com.api.audit.messaging;

import com.api.audit.event.ApiLogEvent;
import com.api.audit.mask.SensitiveValueMasker;
import com.api.audit.model.AuditEnrichment;
import com.api.audit.model.AuditLogRecord;
import com.api.audit.model.AuditOutcome;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.util.StringUtils;

/**
 * Records the consumption of a message.
 *
 * <p><b>Why explicit:</b> HTTP capture works because every request passes one filter. A message has no single
 * entry point — listeners are ordinary methods, called by a container that varies by broker and by
 * configuration. An aspect that intercepts {@code @KafkaListener} would capture the common case and silently
 * miss the rest (manual container configuration, batch listeners, {@code @JmsListener}, a
 * {@code MessageListener} bean). Two explicit calls are honest about what is covered and work everywhere.
 *
 * <pre>{@code
 * @KafkaListener(topics = "orders")
 * public void onOrder(String payload) {
 *   MessageAudit audit = messageAudit.begin("orders", payload);
 *   try {
 *     handle(payload);
 *     audit.success();
 *   } catch (RuntimeException ex) {
 *     audit.failure(ex);
 *     throw ex;
 *   }
 * }
 * }</pre>
 *
 * <p>Both {@code success()} and {@code failure(...)} publish exactly one record, so a listener that forgets to
 * call either leaves a gap rather than a wrong record — visible, not misleading.
 *
 * @author Puneet Swarup
 */
public class MessageAudit {

  private final ApplicationEventPublisher publisher;
  private final String serviceName;
  private final String topic;
  private final String payload;
  private final String messageId;
  private final long startedAt = System.currentTimeMillis();
  private final Map<String, String> tags = new LinkedHashMap<>();
  private final SensitiveValueMasker valueMasker = SensitiveValueMasker.all();
  private final int maxBodySize;

  /**
   * Creates a handle for one message.
   *
   * @param publisher the publisher records are sent through
   * @param serviceName the service name recorded
   * @param topic the topic or queue
   * @param payload the message body, or {@code null} when bodies are not captured
   * @param messageId the broker's message id, when available
   * @param maxBodySize the maximum payload size recorded; {@code <= 0} means no limit
   */
  public MessageAudit(
      ApplicationEventPublisher publisher,
      String serviceName,
      String topic,
      String payload,
      String messageId,
      int maxBodySize) {
    this.publisher = publisher;
    this.serviceName = serviceName;
    this.topic = topic;
    this.payload = payload;
    this.messageId = messageId;
    this.maxBodySize = maxBodySize;
  }

  /**
   * Adds a tag to the record, for example the consumer group.
   *
   * @param key the tag key
   * @param value the tag value
   * @return this handle, for chaining
   */
  public MessageAudit tag(String key, String value) {
    if (StringUtils.hasText(key) && value != null) {
      tags.put(key, value);
    }
    return this;
  }

  /** Records a message that was handled successfully. */
  public void success() {
    publish(null);
  }

  /**
   * Records a message that failed.
   *
   * @param failure the exception thrown by the listener
   */
  public void failure(Throwable failure) {
    publish(failure);
  }

  private void publish(Throwable failure) {
    Map<String, String> recordTags = new LinkedHashMap<>(tags);
    recordTags.put("source", "messaging");
    recordTags.put("topic", topic == null ? "unknown" : topic);
    if (StringUtils.hasText(messageId)) {
      recordTags.put("messageId", messageId);
    }

    AuditLogRecord record =
        AuditLogRecord.builder()
            .serviceName(serviceName)
            .type(failure == null ? "MESSAGE_CONSUMED" : "MESSAGE_CONSUMED_ERROR")
            .description(topic)
            .resource(topic)
            .action("CONSUME")
            .outcome(failure == null ? AuditOutcome.SUCCESS : AuditOutcome.FAILURE)
            .requestBody(maskAndTruncate(payload))
            .duration(System.currentTimeMillis() - startedAt)
            .errorType(failure == null ? null : failure.getClass().getName())
            .errorMessage(failure == null ? null : failure.getMessage())
            .tags(recordTags)
            .timestamp(LocalDateTime.now())
            .build();

    publisher.publishEvent(new ApiLogEvent(AuditEnrichment.enrich(record)));
  }

  private String maskAndTruncate(String body) {
    if (body == null) {
      return null;
    }
    String masked = valueMasker.mask(body);
    if (maxBodySize <= 0 || masked.length() <= maxBodySize) {
      return masked;
    }
    return masked.substring(0, maxBodySize)
        + "[TRUNCATED: message was longer than "
        + maxBodySize
        + " characters]";
  }
}
