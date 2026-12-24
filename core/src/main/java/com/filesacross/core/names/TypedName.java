package com.filesacross.core.names;

import java.util.regex.Pattern;

/** The one check of a name that somebody typed, of a person or of a practice (Q-23). */
public final class TypedName {

  /** Also in the database. */
  private static final int LONGEST = 200;

  /** Characters inside words that nobody can see, such as a soft hyphen. Copied text has them. */
  private static final Pattern UNSEEN = Pattern.compile("\\p{Cf}+");

  /** Every kind of space and line end. */
  private static final Pattern SPACES = Pattern.compile("[\\p{Z}\\p{C}]+");

  private TypedName() {}

  /**
   * On one line, with single spaces. Empty when nothing is left.
   *
   * @param typed or null
   */
  public static String clean(String typed) {
    var seen = typed == null ? "" : UNSEEN.matcher(typed).replaceAll("");
    return SPACES.matcher(seen).replaceAll(" ").strip();
  }

  public static boolean isTooLong(String name) {
    return name.codePointCount(0, name.length()) > LONGEST;
  }
}
