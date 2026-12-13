package com.api.audit.mask;

import java.util.EnumMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Counts the identifiers present in a value, without masking it.
 *
 * <p><b>Why count:</b> masking protects a record, but it cannot tell an operator that a field they never
 * considered is carrying PAN numbers. This answers the question a data-protection review actually asks —
 * "what personal identifiers are we storing, and where" — from the records the library already holds.
 *
 * <p>The same patterns and the same checksum validation as {@link SensitiveValueMasker} are used, so a
 * report can never claim an identifier is present when the masker would leave it alone.
 *
 * @author Puneet Swarup
 */
public final class PiiScanner {

  private static final Pattern PAN = Pattern.compile("\\b[A-Z]{5}[0-9]{4}[A-Z]\\b");
  private static final Pattern AADHAAR =
      Pattern.compile("\\b[2-9]\\d{3}[\\s-]?\\d{4}[\\s-]?\\d{4}\\b");
  private static final Pattern CARD = Pattern.compile("\\b\\d{13,19}\\b");
  private static final Pattern IFSC = Pattern.compile("\\b[A-Z]{4}0[A-Z0-9]{6}\\b");
  private static final Pattern UPI =
      Pattern.compile("\\b[A-Za-z0-9._%+-]{1,64}@[A-Za-z][A-Za-z0-9.-]{1,63}\\b");

  private PiiScanner() {}

  /**
   * Counts the identifiers in a value.
   *
   * @param value the value to scan; may be {@code null}
   * @return counts per kind; kinds with no match are absent
   */
  public static Map<SensitiveValueMasker.Kind, Integer> scan(String value) {
    Map<SensitiveValueMasker.Kind, Integer> counts = new EnumMap<>(SensitiveValueMasker.Kind.class);
    if (value == null || value.isEmpty()) {
      return counts;
    }
    count(counts, SensitiveValueMasker.Kind.PAN, PAN, value, null);
    count(
        counts,
        SensitiveValueMasker.Kind.AADHAAR,
        AADHAAR,
        value,
        SensitiveValueMasker::isVerhoeffValid);
    count(counts, SensitiveValueMasker.Kind.CARD, CARD, value, SensitiveValueMasker::isLuhnValid);
    count(counts, SensitiveValueMasker.Kind.IFSC, IFSC, value, null);
    count(counts, SensitiveValueMasker.Kind.UPI, UPI, value, null);
    return counts;
  }

  private static void count(
      Map<SensitiveValueMasker.Kind, Integer> counts,
      SensitiveValueMasker.Kind kind,
      Pattern pattern,
      String value,
      java.util.function.Predicate<String> extra) {
    Matcher matcher = pattern.matcher(value);
    int found = 0;
    while (matcher.find()) {
      if (extra == null || extra.test(matcher.group())) {
        found++;
      }
    }
    if (found > 0) {
      counts.merge(kind, found, Integer::sum);
    }
  }
}
