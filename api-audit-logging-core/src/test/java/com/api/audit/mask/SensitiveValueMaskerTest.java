package com.api.audit.mask;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SensitiveValueMaskerTest {

  private final SensitiveValueMasker masker = SensitiveValueMasker.all();

  @Test
  @DisplayName("GIVEN a PAN in free text WHEN masked THEN the marker replaces it")
  void masksPan() {
    assertThat(masker.mask("customer ABCDE1234F called")).isEqualTo("customer [MASKED:PAN] called");
  }

  @Test
  @DisplayName("GIVEN a valid Aadhaar WHEN masked THEN it is replaced")
  void masksAadhaar() {
    // Verhoeff-valid twelve digit sequence used as test data.
    String aadhaar = "234567890124";
    assertThat(SensitiveValueMasker.isVerhoeffValid(aadhaar)).isTrue();
    assertThat(masker.mask("aadhaar=" + aadhaar)).isEqualTo("aadhaar=[MASKED:AADHAAR]");
  }

  @Test
  @DisplayName("GIVEN twelve digits failing the checksum WHEN masked THEN they are left alone")
  void leavesNonAadhaarTwelveDigits() {
    String notAadhaar = "234567890123";
    assertThat(SensitiveValueMasker.isVerhoeffValid(notAadhaar)).isFalse();
    assertThat(masker.mask("order " + notAadhaar)).isEqualTo("order " + notAadhaar);
  }

  @Test
  @DisplayName("GIVEN a Luhn-valid card WHEN masked THEN it is replaced")
  void masksCard() {
    assertThat(SensitiveValueMasker.isLuhnValid("4111111111111111")).isTrue();
    assertThat(masker.mask("card 4111111111111111")).isEqualTo("card [MASKED:CARD]");
  }

  @Test
  @DisplayName("GIVEN a number failing Luhn WHEN masked THEN it is left alone")
  void leavesNonCardDigits() {
    assertThat(SensitiveValueMasker.isLuhnValid("4111111111111112")).isFalse();
    assertThat(masker.mask("id 4111111111111112")).isEqualTo("id 4111111111111112");
  }

  @Test
  @DisplayName("GIVEN an IFSC WHEN masked THEN it is replaced")
  void masksIfsc() {
    assertThat(masker.mask("branch HDFC0001234")).isEqualTo("branch [MASKED:IFSC]");
  }

  @Test
  @DisplayName("GIVEN a UPI address WHEN masked THEN it is replaced")
  void masksUpi() {
    assertThat(masker.mask("paid via puneet@okhdfcbank")).isEqualTo("paid via [MASKED:UPI]");
  }

  @Test
  @DisplayName("GIVEN an email WHEN masked THEN it is replaced as a UPI-style address")
  void masksEmail() {
    assertThat(masker.mask("contact alice@example.com")).isEqualTo("contact [MASKED:UPI]");
  }

  @Test
  @DisplayName("GIVEN several identifiers WHEN masked THEN each is replaced in place")
  void masksSeveral() {
    String value = "PAN ABCDE1234F card 4111111111111111 upi a@okaxis";

    assertThat(masker.mask(value))
        .isEqualTo("PAN [MASKED:PAN] card [MASKED:CARD] upi [MASKED:UPI]");
  }

  @Test
  @DisplayName("GIVEN no enabled kinds WHEN masked THEN the value is untouched")
  void disabledKindsLeaveValuesAlone() {
    SensitiveValueMasker none = new SensitiveValueMasker(Set.of());

    assertThat(none.mask("ABCDE1234F")).isEqualTo("ABCDE1234F");
  }

  @Test
  @DisplayName("GIVEN a null or empty value WHEN masked THEN it is returned unchanged")
  void nullIsSafe() {
    assertThat(masker.mask(null)).isNull();
    assertThat(masker.mask("")).isEmpty();
  }

  @Test
  @DisplayName("GIVEN a plain sentence WHEN masked THEN nothing changes")
  void leavesOrdinaryText() {
    String sentence = "order 42 was accepted after 12 attempts";

    assertThat(masker.mask(sentence)).isEqualTo(sentence);
  }

  @Test
  @DisplayName("GIVEN configured kind names WHEN parsed THEN unknown ones are ignored")
  void parsesKinds() {
    assertThat(SensitiveValueMasker.parseKinds(java.util.List.of("pan", " NOPE ", "card")))
        .containsExactlyInAnyOrder(
            SensitiveValueMasker.Kind.PAN, SensitiveValueMasker.Kind.CARD);
  }
}
