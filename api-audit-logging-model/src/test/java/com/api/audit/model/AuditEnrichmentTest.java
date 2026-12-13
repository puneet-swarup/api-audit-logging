package com.api.audit.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AuditEnrichmentTest {

  private AuditLogRecord.AuditLogRecordBuilder base() {
    return AuditLogRecord.builder()
        .serviceName("orders")
        .type("INCOMING")
        .timestamp(LocalDateTime.of(2026, 12, 6, 10, 0));
  }

  @Test
  @DisplayName("GIVEN an inbound record WHEN enriched THEN actor, action, resource and outcome are set")
  void derivesFromHttpFacts() {
    AuditLogRecord enriched =
        AuditEnrichment.enrich(
            base().principalName("alice").method("GET").url("/orders/42").httpStatus(200).build());

    assertThat(enriched.getActor()).isEqualTo("alice");
    assertThat(enriched.getAction()).isEqualTo("GET");
    assertThat(enriched.getResource()).isEqualTo("/orders/42");
    assertThat(enriched.getOutcome()).isEqualTo(AuditOutcome.SUCCESS);
  }

  @Test
  @DisplayName("GIVEN no principal WHEN enriched THEN the actor stays null rather than claiming anonymous")
  void unknownActorStaysNull() {
    AuditLogRecord enriched =
        AuditEnrichment.enrich(base().method("GET").url("/health").httpStatus(200).build());

    // An outbound record never captures identity; writing 'anonymous' would assert something false.
    assertThat(enriched.getActor()).isNull();
  }

  @Test
  @DisplayName("GIVEN an error status WHEN enriched THEN the outcome is FAILURE")
  void errorStatusIsFailure() {
    AuditLogRecord enriched =
        AuditEnrichment.enrich(base().method("POST").url("/orders").httpStatus(500).build());

    assertThat(enriched.getOutcome()).isEqualTo(AuditOutcome.FAILURE);
  }

  @Test
  @DisplayName("GIVEN an error type and no status WHEN enriched THEN the outcome is FAILURE")
  void errorTypeIsFailure() {
    AuditLogRecord enriched = AuditEnrichment.enrich(base().errorType("IOException").build());

    assertThat(enriched.getOutcome()).isEqualTo(AuditOutcome.FAILURE);
  }

  @Test
  @DisplayName("GIVEN an authorization denial WHEN enriched THEN the outcome is DENIED")
  void denialIsDenied() {
    AuditLogRecord enriched =
        AuditEnrichment.enrich(
            base().type("auth.authz.denied").principalName("alice").httpStatus(403).build());

    assertThat(enriched.getOutcome()).isEqualTo(AuditOutcome.DENIED);
  }

  @Test
  @DisplayName("GIVEN nothing to go on WHEN enriched THEN the outcome is UNKNOWN")
  void noFactsMeansUnknown() {
    AuditLogRecord enriched = AuditEnrichment.enrich(base().build());

    assertThat(enriched.getOutcome()).isEqualTo(AuditOutcome.UNKNOWN);
    assertThat(enriched.getAction()).isNull();
    assertThat(enriched.getResource()).isNull();
  }

  @Test
  @DisplayName("GIVEN explicitly set fields WHEN enriched THEN they are never overwritten")
  void explicitValuesWin() {
    AuditLogRecord enriched =
        AuditEnrichment.enrich(
            base().actor("service-account")
                .action("DELETE")
                .resource("orders/42")
                .outcome(AuditOutcome.DENIED)
                .principalName("alice")
                .method("GET")
                .httpStatus(200)
                .build());

    assertThat(enriched.getActor()).isEqualTo("service-account");
    assertThat(enriched.getAction()).isEqualTo("DELETE");
    assertThat(enriched.getResource()).isEqualTo("orders/42");
    assertThat(enriched.getOutcome()).isEqualTo(AuditOutcome.DENIED);
  }

  @Test
  @DisplayName("GIVEN a null record WHEN enriched THEN null is returned rather than thrown")
  void nullIsSafe() {
    assertThat(AuditEnrichment.enrich(null)).isNull();
  }

  @Test
  @DisplayName("GIVEN an already enriched record WHEN enriched again THEN nothing changes")
  void isIdempotent() {
    AuditLogRecord once =
        AuditEnrichment.enrich(base().principalName("alice").method("GET").url("/o").httpStatus(200).build());
    AuditLogRecord twice = AuditEnrichment.enrich(once);

    assertThat(twice).isSameAs(once);
  }

  @Test
  @DisplayName("GIVEN a record with tags WHEN enriched THEN the tags survive")
  void tagsSurvive() {
    AuditLogRecord enriched =
        AuditEnrichment.enrich(base().principalName("alice").tags(java.util.Map.of("env", "test")).build());

    assertThat(enriched.getTags()).containsEntry("env", "test");
  }

  @Test
  @DisplayName("GIVEN a denial in mixed case WHEN enriched THEN it is still DENIED")
  void denialIsCaseInsensitive() {
    AuditLogRecord enriched = AuditEnrichment.enrich(base().type("AUTH.Authz.Denied").httpStatus(403).build());

    assertThat(enriched.getOutcome()).isEqualTo(AuditOutcome.DENIED);
  }
}
