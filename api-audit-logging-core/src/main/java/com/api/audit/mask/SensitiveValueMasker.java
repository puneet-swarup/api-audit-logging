package com.api.audit.mask;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Masks high-risk identifiers found inside string <em>values</em>, regardless of the field name.
 *
 * <p><b>Why field-name masking is not enough:</b> the existing masker redacts a value when its key is
 * sensitive. A PAN or an Aadhaar number in a free-text field — a note, an error message, a callback URL,
 * a form body posted as {@code text/plain} — has an innocent key and would be stored verbatim for the
 * retention period. For an audit log that is the worst place to keep it: long-lived, widely readable,
 * and shipped to a SIEM.
 *
 * <p><b>Checksums, not just shapes.</b> A twelve-digit number is an Aadhaar number only if it passes the
 * Verhoeff check, and a sixteen-digit number is a card only if it passes Luhn. Using the checksums keeps
 * false positives out — an order id or a timestamp that happens to be twelve digits is left alone — so
 * the masking can be on by default without making records unreadable.
 *
 * <p>Each replacement records <em>what</em> was found ({@code [MASKED:PAN]}), because "a PAN appeared
 * here" is itself audit-relevant, while the value is not.
 *
 * @author Puneet Swarup
 */
public final class SensitiveValueMasker {

  /** The identifier families this masker understands. */
  public enum Kind {
    /** Indian Permanent Account Number: five letters, four digits, one letter. */
    PAN,
    /** Indian Aadhaar number: twelve digits with a Verhoeff check digit. */
    AADHAAR,
    /** Payment card number: thirteen to nineteen digits passing Luhn. */
    CARD,
    /** Indian IFSC bank code: four letters, a zero, six alphanumerics. */
    IFSC,
    /** UPI virtual payment address, or an email address. */
    UPI
  }

  private static final Pattern PAN = Pattern.compile("\\b[A-Z]{5}[0-9]{4}[A-Z]\\b");
  private static final Pattern AADHAAR = Pattern.compile("\\b[2-9]\\d{3}[\\s-]?\\d{4}[\\s-]?\\d{4}\\b");
  private static final Pattern CARD = Pattern.compile("\\b\\d{13,19}\\b");
  private static final Pattern IFSC = Pattern.compile("\\b[A-Z]{4}0[A-Z0-9]{6}\\b");
  private static final Pattern UPI =
      Pattern.compile("\\b[A-Za-z0-9._%+-]{1,64}@[A-Za-z][A-Za-z0-9.-]{1,63}\\b");

  private static final int[][] VERHOEFF_D = {
    {0, 1, 2, 3, 4, 5, 6, 7, 8, 9},
    {1, 2, 3, 4, 0, 6, 7, 8, 9, 5},
    {2, 3, 4, 0, 1, 7, 8, 9, 5, 6},
    {3, 4, 0, 1, 2, 8, 9, 5, 6, 7},
    {4, 0, 1, 2, 3, 9, 5, 6, 7, 8},
    {5, 9, 8, 7, 6, 0, 4, 3, 2, 1},
    {6, 5, 9, 8, 7, 1, 0, 4, 3, 2},
    {7, 6, 5, 9, 8, 2, 1, 0, 4, 3},
    {8, 7, 6, 5, 9, 3, 2, 1, 0, 4},
    {9, 8, 7, 6, 5, 4, 3, 2, 1, 0}
  };

  private static final int[][] VERHOEFF_P = {
    {0, 1, 2, 3, 4, 5, 6, 7, 8, 9},
    {1, 5, 7, 6, 2, 8, 3, 0, 9, 4},
    {5, 8, 0, 3, 7, 9, 6, 1, 4, 2},
    {8, 9, 1, 6, 0, 4, 3, 5, 2, 7},
    {9, 4, 5, 3, 1, 2, 6, 8, 7, 0},
    {4, 2, 8, 6, 5, 7, 3, 9, 0, 1},
    {2, 7, 9, 3, 8, 0, 6, 4, 1, 5},
    {7, 0, 4, 6, 9, 1, 3, 2, 5, 8}
  };

  private final Set<Kind> enabled;

  /**
   * Creates a masker for the given kinds.
   *
   * @param kinds the identifier families to mask; empty disables value masking entirely
   */
  public SensitiveValueMasker(Set<Kind> kinds) {
    this.enabled = kinds == null ? Set.of() : new LinkedHashSet<>(kinds);
  }

  /**
   * Creates a masker with every kind enabled.
   *
   * @return the default masker
   */
  public static SensitiveValueMasker all() {
    return new SensitiveValueMasker(Set.of(Kind.values()));
  }

  /**
   * Masks the identifiers found in a string.
   *
   * @param value the value to scan; may be {@code null}
   * @return the masked value, or the original when nothing matched
   */
  public String mask(String value) {
    if (value == null || value.isEmpty() || enabled.isEmpty()) {
      return value;
    }
    String result = value;
    if (enabled.contains(Kind.PAN)) {
      result = replaceAll(result, PAN, "[MASKED:PAN]", null);
    }
    if (enabled.contains(Kind.AADHAAR)) {
      result = replaceAll(result, AADHAAR, "[MASKED:AADHAAR]", SensitiveValueMasker::isVerhoeffValid);
    }
    if (enabled.contains(Kind.CARD)) {
      result = replaceAll(result, CARD, "[MASKED:CARD]", SensitiveValueMasker::isLuhnValid);
    }
    if (enabled.contains(Kind.IFSC)) {
      result = replaceAll(result, IFSC, "[MASKED:IFSC]", null);
    }
    if (enabled.contains(Kind.UPI)) {
      result = replaceAll(result, UPI, "[MASKED:UPI]", null);
    }
    return result;
  }

  /**
   * Reports which kinds are enabled.
   *
   * @return the enabled kinds
   */
  public Set<Kind> enabledKinds() {
    return Set.copyOf(enabled);
  }

  private static String replaceAll(
      String input, Pattern pattern, String replacement, java.util.function.Predicate<String> extra) {
    Matcher matcher = pattern.matcher(input);
    List<int[]> spans = new ArrayList<>();
    while (matcher.find()) {
      String match = matcher.group();
      if (extra == null || extra.test(match)) {
        spans.add(new int[] {matcher.start(), matcher.end()});
      }
    }
    if (spans.isEmpty()) {
      return input;
    }
    StringBuilder out = new StringBuilder(input.length());
    int cursor = 0;
    for (int[] span : spans) {
      out.append(input, cursor, span[0]).append(replacement);
      cursor = span[1];
    }
    out.append(input.substring(cursor));
    return out.toString();
  }

  /**
   * Verhoeff check used by Aadhaar: the weighted sum of all digits must be zero.
   *
   * @param candidate the digits, possibly containing spaces or dashes
   * @return {@code true} when the check digit is correct
   */
  static boolean isVerhoeffValid(String candidate) {
    String digits = candidate.replaceAll("[\\s-]", "");
    if (digits.length() != 12) {
      return false;
    }
    int c = 0;
    int[] reversed = new int[digits.length()];
    for (int i = 0; i < digits.length(); i++) {
      char ch = digits.charAt(digits.length() - 1 - i);
      if (!Character.isDigit(ch)) {
        return false;
      }
      reversed[i] = ch - '0';
    }
    for (int i = 0; i < reversed.length; i++) {
      c = VERHOEFF_D[c][VERHOEFF_P[i % 8][reversed[i]]];
    }
    return c == 0;
  }

  /**
   * Luhn check for card numbers.
   *
   * @param candidate the digits
   * @return {@code true} when the check digit is correct
   */
  static boolean isLuhnValid(String candidate) {
    int sum = 0;
    boolean doubleIt = false;
    for (int i = candidate.length() - 1; i >= 0; i--) {
      char ch = candidate.charAt(i);
      if (!Character.isDigit(ch)) {
        return false;
      }
      int digit = ch - '0';
      if (doubleIt) {
        digit *= 2;
        if (digit > 9) {
          digit -= 9;
        }
      }
      sum += digit;
      doubleIt = !doubleIt;
    }
    return sum % 10 == 0;
  }

  /**
   * Parses configured kind names, ignoring unknown ones.
   *
   * @param names the configured names
   * @return the parsed kinds
   */
  public static Set<Kind> parseKinds(List<String> names) {
    Set<Kind> kinds = new LinkedHashSet<>();
    if (names == null) {
      return kinds;
    }
    for (String name : names) {
      if (name == null || name.isBlank()) {
        continue;
      }
      try {
        kinds.add(Kind.valueOf(name.trim().toUpperCase(Locale.ROOT)));
      } catch (IllegalArgumentException ignored) {
        // An unknown kind is a configuration typo; the rest still apply.
      }
    }
    return kinds;
  }
}
