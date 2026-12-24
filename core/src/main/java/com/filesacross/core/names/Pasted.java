package com.filesacross.core.names;

import java.text.Normalizer;
import java.util.regex.Pattern;

/** Numbers and codes that somebody typed or pasted, for the one check of each kind. */
public final class Pasted {

  private static final int LONGEST_TYPED = 100;

  /** Every kind of space, and characters that nobody can see. Copied text often has them. */
  private static final Pattern UNSEEN = Pattern.compile("[\\s\\p{Z}\\p{C}]");

  private Pasted() {}

  /**
   * Without spaces, and with wide digits and signs as plain ones. Empty when nothing is left, or
   * when it is far too long.
   *
   * @param typed or null
   */
  public static String compact(String typed) {
    if (typed == null || typed.length() > LONGEST_TYPED) {
      return "";
    }
    return UNSEEN
        .matcher(Normalizer.normalize(UNSEEN.matcher(typed).replaceAll(""), Normalizer.Form.NFKC))
        .replaceAll("");
  }

  public static boolean isBlank(String typed) {
    return typed == null || UNSEEN.matcher(typed).replaceAll("").isEmpty();
  }
}
