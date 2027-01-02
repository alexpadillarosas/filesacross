package com.filesacross.core.practices;

import com.filesacross.core.names.Pasted;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * An Australian phone number, as it is dialled within Australia: with the area code, a mobile
 * number, or one that begins with 13, 1300 or 1800. This is the one check of it (Q-23). However it
 * was typed, the same number is always written in one way.
 */
public record PhoneNumber(String digits) {

  /** The same as in the database. */
  private static final Pattern SHAPE =
      Pattern.compile("0[2378][2-9][0-9]{7}|0[45][0-9]{8}|1[38]00[0-9]{6}|13[1-9][0-9]{3}");

  /** What people write between the digits: brackets, dots, slashes and every kind of dash. */
  private static final Pattern BETWEEN = Pattern.compile("[()./\\p{Pd}\u2212]");

  /** As from another country. Some write "+61 (0)2", although the 0 is never dialled then. */
  private static final Pattern FROM_ABROAD = Pattern.compile("(?:\\+|0011|00)61(0?)([0-9]+)");

  public PhoneNumber {
    if (!SHAPE.matcher(digits).matches()) {
      throw new IllegalArgumentException("Not a phone number");
    }
  }

  /** As an Australian number is usually written, such as (02) 5550 1234 or 0491 570 006. */
  public static String grouped(String digits) {
    return digits
        .replaceFirst("^(0[2378])(\\d{4})(\\d{4})$", "($1) $2 $3")
        .replaceFirst("^(0[45]\\d\\d|1[38]00)(\\d{3})(\\d{3})$", "$1 $2 $3")
        .replaceFirst("^(13)(\\d\\d)(\\d\\d)$", "$1 $2 $3");
  }

  /** Nothing when it isn't a complete one. */
  public static Optional<PhoneNumber> of(String typed) {
    var plain = dialled(typed);
    return SHAPE.matcher(plain).matches() ? Optional.of(new PhoneNumber(plain)) : Optional.empty();
  }

  /**
   * What was typed, as it is dialled within Australia. It can be a part of a number, or none at
   * all.
   */
  public static String dialled(String typed) {
    var plain = BETWEEN.matcher(Pasted.compact(typed)).replaceAll("");
    var abroad = FROM_ABROAD.matcher(plain);
    if (abroad.matches()) {
      var rest = abroad.group(2);
      plain = rest.startsWith("1") && abroad.group(1).isEmpty() ? rest : "0" + rest;
    }
    return plain;
  }
}
