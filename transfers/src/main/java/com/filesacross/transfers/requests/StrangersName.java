package com.filesacross.transfers.requests;

import com.filesacross.core.names.TypedName;
import com.filesacross.transfers.requests.WrongPublicForm.FormFault;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The check of every name that a stranger types on a public page, of a person or of an Old
 * Practice, and of the words that say why somebody may sign. It is stricter than the one for Staff,
 * because others read such a name as if it came from the practice: it holds no number of a
 * document, no web address and no sentence. It can't know every sentence, and it doesn't stop
 * anybody who means to get round it.
 */
final class StrangersName {

  /** More than in the longest names. */
  private static final int MOST_WORDS = 12;

  /** Shorter words before a full stop are short for something, such as "St. John". */
  private static final int LONGEST_SHORT = 3;

  private static final Set<String> SHORT_FOR_MORE =
      Set.of("prof", "assoc", "messrs", "bros", "corp");

  /** What stands before a full stop and a name without a space, such as "St.John". */
  private static final Set<String> TITLES =
      Set.of("st", "ste", "mt", "dr", "mr", "mrs", "ms", "prof", "sr", "jr");

  /** What people write without a space after the first full stop. */
  private static final Set<String> PAIRS = Set.of("pty.ltd", "pty.limited", "co.ltd", "assoc.prof");

  /** The ends of many web addresses. Nobody writes them after a full stop in a name. */
  private static final Set<String> ENDS =
      Set.of("com", "net", "org", "edu", "gov", "info", "biz", "app", "io", "au", "nz", "uk");

  private StrangersName() {}

  /**
   * The first thing that is wrong with it, or nothing.
   *
   * @param name after {@link TypedName#clean}
   */
  static Optional<FormFault> faultIn(Connection connection, String name) throws SQLException {
    if (TypedName.isMissing(name)) {
      return Optional.of(FormFault.MISSING);
    }
    if (PatientDetails.isTooLong(connection, name)) {
      return Optional.of(FormFault.TOO_LONG);
    }
    return faultInWords(name);
  }

  /** As above, for one that is there and isn't too long. */
  static Optional<FormFault> faultInWords(String name) {
    if (DocumentNumber.isIn(name)) {
      return Optional.of(FormFault.LIKE_NUMBER);
    }
    if (WhoSigns.hasOtherSigns(name)) {
      return Optional.of(FormFault.OTHER_SIGNS);
    }
    // A full stop of another script looks the same, and programs read it as one.
    var plain = WhoSigns.plain(name).replace('\u3002', '.').toLowerCase(Locale.ROOT);
    var words = List.of(plain.split(" "));
    if (words.stream().anyMatch(StrangersName::isWebAddress)) {
      return Optional.of(FormFault.LIKE_ADDRESS);
    }
    return isSentence(words) ? Optional.of(FormFault.LIKE_SENTENCE) : Optional.empty();
  }

  /** Such as example.com or www.example, but not J.R.Smith or St.John. */
  private static boolean isWebAddress(String word) {
    var parts =
        Arrays.stream(word.split("\\."))
            .map(StrangersName::lettersAndDigits)
            .filter(part -> !part.isEmpty())
            .toList();
    if (parts.size() < 2) {
      return false;
    }
    if (parts.getFirst().equals("www") || ENDS.contains(parts.getLast())) {
      return true;
    }
    for (var place = 1; place < parts.size(); place++) {
      var before = parts.get(place - 1);
      var after = parts.get(place);
      if (before.length() > 1
          && after.length() > 1
          && !TITLES.contains(before)
          && !PAIRS.contains(before + "." + after)) {
        return true;
      }
    }
    return false;
  }

  /** Too many words, or a longer word with a full stop before the next one. */
  private static boolean isSentence(List<String> words) {
    return words.size() > MOST_WORDS
        || words.stream()
            .limit(words.size() - 1L)
            .filter(word -> word.endsWith("."))
            .map(StrangersName::lastPartOf)
            .anyMatch(word -> word.length() > LONGEST_SHORT && !SHORT_FOR_MORE.contains(word));
  }

  /** What stands between the full stop at the end and the sign before, such as in "O'Brien-St." */
  private static String lastPartOf(String word) {
    var end = word.length();
    while (end > 0 && word.charAt(end - 1) == '.') {
      end--;
    }
    var start = end;
    while (start > 0 && Character.isLetterOrDigit(word.charAt(start - 1))) {
      start--;
    }
    return word.substring(start, end);
  }

  private static String lettersAndDigits(String text) {
    var left = new StringBuilder();
    text.codePoints().filter(Character::isLetterOrDigit).forEach(left::appendCodePoint);
    return left.toString();
  }
}
