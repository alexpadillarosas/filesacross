package com.filesacross.transfers.directory;

import com.filesacross.core.names.Alphabets;
import java.util.regex.Pattern;

/** Names and suburbs with unusual letters or words, which the Super Admin looks at. */
final class Doubtful {

  /** Everything except the letters, accents and digits of the languages of Western Europe. */
  private static final Pattern UNUSUAL_LETTER =
      Pattern.compile("[\\p{L}\\p{M}\\p{N}&&[^\\x{0}-\\x{17F}\\x{300}-\\x{36F}]]");

  private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+");

  /** Such as "2000", "1st" and "24hr". */
  private static final Pattern NUMBER =
      Pattern.compile("[0-9]+(st|nd|rd|th|h|hr|hrs|hour|day|days)?", Pattern.CASE_INSENSITIVE);

  private static final Pattern DIGIT = Pattern.compile("\\p{N}");

  private Doubtful() {}

  static boolean is(String name, String suburb) {
    var both = name + " " + suburb;
    return Alphabets.areMixedIn(both)
        || UNUSUAL_LETTER.matcher(both).find()
        || WORD.matcher(both)
            .results()
            .map(word -> word.group())
            .anyMatch(word -> DIGIT.matcher(word).find() && !NUMBER.matcher(word).matches());
  }
}
