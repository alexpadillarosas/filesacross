package com.filesacross.core.practices;

import java.util.regex.Pattern;

/**
 * An Australian Business Number: 11 digits, of which the first two are check digits. This is the
 * one check of it (Q-23). It says nothing about whether the number was ever given to somebody.
 */
public record Abn(String digits) implements AbnCheck {

  /** From "Format of the ABN" of the Australian Business Register. */
  private static final int[] WEIGHTS = {10, 1, 3, 5, 7, 9, 11, 13, 15, 17, 19};

  private static final int DIVISOR = 89;

  /** Every kind of space, and characters that nobody can see. Copied text often has them. */
  private static final Pattern UNSEEN = Pattern.compile("[\\s\\p{Z}\\p{Cf}]");

  private static final Pattern SHAPE = Pattern.compile("[0-9]{11}");
  private static final int LONGEST_TYPED = 100;

  public Abn {
    if (faultIn(digits) != null) {
      throw new IllegalArgumentException("Not an ABN");
    }
  }

  /**
   * @param typed with or without spaces, or null
   */
  public static AbnCheck check(String typed) {
    if (typed == null || typed.length() > LONGEST_TYPED) {
      return Fault.NOT_11_DIGITS;
    }
    var digits = UNSEEN.matcher(typed).replaceAll("");
    var fault = faultIn(digits);
    return fault == null ? new Abn(digits) : fault;
  }

  private static Fault faultIn(String digits) {
    if (!SHAPE.matcher(digits).matches()) {
      return Fault.NOT_11_DIGITS;
    }
    // The first digit counts one less, so it can't be 0.
    var sum = -WEIGHTS[0];
    for (var place = 0; place < WEIGHTS.length; place++) {
      sum += (digits.charAt(place) - '0') * WEIGHTS[place];
    }
    return digits.charAt(0) != '0' && sum % DIVISOR == 0 ? null : Fault.WRONG_CHECK_DIGITS;
  }
}
