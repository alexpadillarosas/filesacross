package com.filesacross.core.names;

import java.util.regex.Pattern;

/** The one check of a name that somebody typed, of a person or of a practice (Q-23). */
public final class TypedName {

  /** Also in the database. */
  private static final int LONGEST = 200;

  /**
   * Characters inside words that nobody can see, such as a soft hyphen. Copied text has them. Some
   * count as letters or signs: joiners and fillers, variation selectors and the empty Braille sign.
   */
  private static final Pattern UNSEEN =
      Pattern.compile(
          "[\\p{Cf}\\x{34F}\\x{115F}\\x{1160}\\x{17B4}\\x{17B5}\\x{180B}-\\x{180F}\\x{2065}\\x{2800}"
              + "\\x{3164}\\x{FE00}-\\x{FE0F}\\x{FFA0}\\x{FFF0}-\\x{FFF8}\\x{E0000}-\\x{E0FFF}]+");

  private static final Pattern LETTER_OR_DIGIT = Pattern.compile("[\\p{L}\\p{N}]");

  /** Every kind of space and line end. */
  private static final Pattern SPACES = Pattern.compile("[\\p{Z}\\p{C}]+");

  private TypedName() {}

  /** Whether there is anything in it that nobody can see. */
  public static boolean hasUnseen(String text) {
    return UNSEEN.matcher(text).find();
  }

  /**
   * On one line, with single spaces. Empty when nothing is left.
   *
   * @param typed or null
   */
  public static String clean(String typed) {
    var seen = typed == null ? "" : UNSEEN.matcher(typed).replaceAll("");
    return SPACES.matcher(seen).replaceAll(" ").strip();
  }

  /**
   * Whether nothing in it can name anybody.
   *
   * @param name after {@link #clean}
   */
  public static boolean isMissing(String name) {
    return !LETTER_OR_DIGIT.matcher(name).find();
  }

  public static boolean isTooLong(String name) {
    return name.codePointCount(0, name.length()) > LONGEST;
  }
}
