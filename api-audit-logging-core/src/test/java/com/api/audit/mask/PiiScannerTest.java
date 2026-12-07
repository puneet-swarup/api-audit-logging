package com.api.audit.mask;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PiiScannerTest {

  @Test
  @DisplayName("GIVEN a value with a PAN WHEN scanned THEN one PAN is counted")
  void countsPan() {
    assertThat(PiiScanner.scan("pan ABCDE1234F here"))
        .containsEntry(SensitiveValueMasker.Kind.PAN, 1);
  }

  @Test
  @DisplayName("GIVEN several identifiers WHEN scanned THEN each is counted")
  void countsSeveral() {
    var counts = PiiScanner.scan("ABCDE1234F 4111111111111111 a@okhdfcbank HDFC0001234");

    assertThat(counts)
        .containsEntry(SensitiveValueMasker.Kind.PAN, 1)
        .containsEntry(SensitiveValueMasker.Kind.CARD, 1)
        .containsEntry(SensitiveValueMasker.Kind.UPI, 1)
        .containsEntry(SensitiveValueMasker.Kind.IFSC, 1);
  }

  @Test
  @DisplayName("GIVEN a number failing the checksum WHEN scanned THEN it is not counted")
  void ignoresNonIdentifiers() {
    assertThat(PiiScanner.scan("order 4111111111111112 and 234567890123")).isEmpty();
  }

  @Test
  @DisplayName("GIVEN a null or plain value WHEN scanned THEN nothing is counted")
  void handlesEmpty() {
    assertThat(PiiScanner.scan(null)).isEmpty();
    assertThat(PiiScanner.scan("order 42 accepted")).isEmpty();
  }

  @Test
  @DisplayName("GIVEN the same kind twice WHEN scanned THEN both are counted")
  void countsRepeats() {
    assertThat(PiiScanner.scan("ABCDE1234F and FGHIJ5678K"))
        .containsEntry(SensitiveValueMasker.Kind.PAN, 2);
  }
}
