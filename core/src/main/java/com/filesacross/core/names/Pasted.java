package com.filesacross.core.names;

import java.text.Normalizer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What somebody typed or pasted, for the one check of each kind. */
public final class Pasted {

  private static final int LONGEST_TYPED = 100;

  /** Every kind of space, and characters that nobody can see. Copied text often has them. */
  private static final Pattern UNSEEN = Pattern.compile("[\\s\\p{Z}\\p{C}]");

  private static final Pattern UNSEEN_AT_THE_ENDS =
      Pattern.compile("^[\\p{Z}\\p{C}]+|[\\p{Z}\\p{C}]+$");

  /** Letters, digits and signs as wide as a Chinese character: the same ones in another form. */
  private static final Pattern WIDE = Pattern.compile("[\uFF01-\uFF5E]");

  private static final int WIDE_TO_PLAIN = 0xFF01 - '!';

  private Pasted() {}

  /**
   * An address, with wide characters as plain ones and nothing unseen around it. Unlike in {@link
   * #compact}, everything else stays, so that it can't become another address.
   */
  public static String plain(String typed) {
    return WIDE.matcher(withoutUnseenEnds(typed))
        .replaceAll(wide ->
            Matcher.quoteReplacement(Character.toString(wide.group().charAt(0) - WIDE_TO_PLAIN)));
  }

  /** With everything between the ends as it was. */
  public static String withoutUnseenEnds(String typed) {
    return UNSEEN_AT_THE_ENDS.matcher(typed).replaceAll("");
  }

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
