package com.filesacross.transfers.requests;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Finds what looks like the number of an identity document in something that somebody typed,
 * because such a number must never be kept. It can't know, and it doesn't stop anybody who means to
 * get round it.
 *
 * <p>Digits count together until a longer word comes, whatever signs, single letters or words of
 * two letters stand between them. Dates, times and ages don't count, and neither does a year or a
 * small number that stands alone or in a list.
 */
final class DocumentNumber {

  /** Fewer than in any number of a passport, a licence or a card. */
  private static final int FEWEST = 5;

  private static final Set<String> AFTER_A_SMALL_NUMBER =
      Set.of(
          "year", "years", "yr", "yrs", "yo", "month", "months", "mths", "weeks", "am", "pm", "st",
          "nd", "rd", "th");

  private static final Set<String> MONTHS =
      Set.of(
          "jan",
          "feb",
          "mar",
          "apr",
          "may",
          "jun",
          "jul",
          "aug",
          "sep",
          "sept",
          "oct",
          "nov",
          "dec",
          "january",
          "february",
          "march",
          "april",
          "june",
          "july",
          "august",
          "september",
          "october",
          "november",
          "december");

  /**
   * @param text only letters and digits
   * @param before what stands between it and the word before
   */
  private record Word(String text, String before) {

    int length() {
      return text.codePointCount(0, text.length());
    }

    int digits() {
      return (int) text.codePoints().filter(Character::isDigit).count();
    }

    /** Letters beside digits are a part of the number. */
    int count() {
      return digits() == 0 ? 0 : length();
    }

    /** Between these limits. Longer ones than a year are none of what is asked here. */
    boolean isIn(int from, int to) {
      if (digits() != length() || text.length() > 4) {
        return false;
      }
      var number = number();
      return number >= from && number <= to;
    }

    private int number() {
      var number = 0;
      for (var place = 0; place < text.length(); place++) {
        number = number * 10 + Character.digit(text.charAt(place), 10);
      }
      return number;
    }

    boolean isYear() {
      return isIn(1880, 2100);
    }

    boolean isShortYear() {
      return text.length() == 2 && isIn(0, 99);
    }

    boolean isDay() {
      return text.length() <= 2 && isIn(1, 31);
    }

    boolean isMonthName() {
      return MONTHS.contains(text);
    }

    boolean isMonth() {
      return isMonthName() || text.length() <= 2 && isIn(1, 12);
    }

    boolean isSmall() {
      return length() <= 3 && digits() <= 2;
    }

    /** It can stand between two parts of a number, or in a list. */
    boolean isBetween() {
      return digits() == 0
          && (length() == 2 && !AFTER_A_SMALL_NUMBER.contains(text) || text.equals("and"));
    }

    /** Whatever comes after it is about something else. */
    boolean isLong() {
      return digits() == 0
          && length() > 2
          && !isBetween()
          && !isMonthName()
          && !AFTER_A_SMALL_NUMBER.contains(text);
    }

    /** Such as in a list: a space and a sign. */
    boolean beginsAnother() {
      return !before.isBlank() && before.codePoints().anyMatch(Character::isWhitespace);
    }
  }

  private DocumentNumber() {}

  static boolean isIn(String text) {
    var words = words(Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT));
    var count = 0;
    var part = new ArrayList<Word>();
    for (var word : words) {
      if (word.isLong() || word.isBetween() || word.beginsAnother()) {
        count += count(part);
        part.clear();
        if (count >= FEWEST) {
          return true;
        }
      }
      if (word.isLong()) {
        count = 0;
      } else if (!word.isBetween()) {
        part.add(word);
      }
    }
    return count + count(part) >= FEWEST;
  }

  private static List<Word> words(String text) {
    var words = new ArrayList<Word>();
    var word = new StringBuilder();
    var between = new StringBuilder();
    // The space at the end ends the last word.
    for (var sign : (text + " ").codePoints().toArray()) {
      if (Character.isLetterOrDigit(sign)) {
        word.appendCodePoint(sign);
        continue;
      }
      if (!word.isEmpty()) {
        words.add(new Word(word.toString(), between.toString()));
        word.setLength(0);
        between.setLength(0);
      }
      between.appendCodePoint(sign);
    }
    return words;
  }

  /**
   * How much of it can belong to a number.
   *
   * @param part what stands together, without a list or a longer word in it
   */
  private static int count(List<Word> part) {
    var rest = new ArrayList<>(part);
    // First, so that a date isn't taken for a part of something longer because of them.
    for (var place = 0; place < rest.size(); ) {
      var length = Math.max(lengthOfTime(rest, place), lengthOfSmallNumber(rest, place));
      rest.subList(place, place + length).clear();
      place += length == 0 ? 1 : 0;
    }
    for (var place = 0; place < rest.size(); ) {
      var length = lengthOfDate(rest, place);
      rest.subList(place, place + length).clear();
      place += length == 0 ? 1 : 0;
    }
    rest.removeIf(word -> word.digits() == 0);
    if (rest.stream().allMatch(Word::isYear) || rest.size() == 1 && rest.getFirst().isSmall()) {
      return 0;
    }
    return rest.stream().mapToInt(Word::count).sum();
  }

  /** How many words from here are a time, such as 9:15, 10.30am or 10:30:15. */
  private static int lengthOfTime(List<Word> words, int place) {
    if (place + 1 >= words.size() || !words.get(place).isIn(0, 23)) {
      return 0;
    }
    var sign = words.get(place + 1).before();
    if (words.get(place).length() > 2
        || !(sign.equals(":") || sign.equals("."))
        || !isMinute(words.get(place + 1))) {
      return 0;
    }
    var hasSeconds =
        sign.equals(":") && goesOn(words, place + 2, sign) && isMinute(words.get(place + 2));
    var length = hasSeconds ? 3 : 2;
    return isPartOfMore(words, place, length, sign) ? 0 : length;
  }

  private static boolean isMinute(Word word) {
    var text = word.text();
    var end = digitsFrom(text, 0);
    var after = text.substring(end);
    return end == 2
        && text.charAt(0) < '6'
        && (after.isEmpty() || after.equals("am") || after.equals("pm"));
  }

  /** How many words from here are an age or the like, such as 16 years, 16yo or 2nd. */
  private static int lengthOfSmallNumber(List<Word> words, int place) {
    var text = words.get(place).text();
    var end = digitsFrom(text, 0);
    if (isDateInOneWord(text)) {
      return 1;
    }
    if (end == 0 || end > 3) {
      return 0;
    }
    if (end < text.length()) {
      return AFTER_A_SMALL_NUMBER.contains(text.substring(end)) ? 1 : 0;
    }
    return place + 1 < words.size() && AFTER_A_SMALL_NUMBER.contains(words.get(place + 1).text())
        ? 2
        : 0;
  }

  /** Such as 23apr1961. */
  private static boolean isDateInOneWord(String text) {
    var day = digitsFrom(text, 0);
    var month = day;
    while (month < text.length() && Character.isLetter(text.charAt(month))) {
      month++;
    }
    var year = text.length() - month;
    return (day == 1 || day == 2)
        && (year == 2 || year == 4)
        && digitsFrom(text, month) == text.length()
        && MONTHS.contains(text.substring(day, month));
  }

  /** Where the digits end that begin there. */
  private static int digitsFrom(String text, int start) {
    var end = start;
    while (end < text.length() && Character.isDigit(text.charAt(end))) {
      end++;
    }
    return end;
  }

  /**
   * How many words from here are a date, such as 23/4/1961, 1961-04-23, 23 April 1961 or 4/2027, or
   * two years, such as 2019-20. In numbers alone, it is none when it is a part of something longer.
   */
  private static int lengthOfDate(List<Word> words, int place) {
    if (place + 1 >= words.size()) {
      return 0;
    }
    var first = words.get(place);
    var second = words.get(place + 1);
    var sign = second.before();
    var hasName = first.isMonthName() || second.isMonthName();
    var isClear = hasName || !sign.isBlank();
    var length = 0;
    if (place + 2 < words.size() && words.get(place + 2).before().equals(sign)) {
      var third = words.get(place + 2);
      var endsWithYear = third.isYear() || isClear && third.isShortYear();
      if (first.isDay() && second.isMonth() && endsWithYear
          || first.isMonthName() && second.isDay() && endsWithYear
          || first.isYear() && second.isMonth() && third.isDay()) {
        length = 3;
      }
    }
    if (length == 0
        && isClear
        && (first.isMonth() && second.isYear() || isNextYear(first, second))) {
      length = 2;
    }
    return !hasName && isPartOfMore(words, place, length, sign) ? 0 : length;
  }

  private static boolean isNextYear(Word year, Word next) {
    return year.isYear() && next.isShortYear() && (year.number() + 1) % 100 == next.number();
  }

  /** Whether the same sign goes on before or after these words. */
  private static boolean isPartOfMore(List<Word> words, int place, int length, String sign) {
    return place > 0 && words.get(place - 1).digits() > 0 && words.get(place).before().equals(sign)
        || goesOn(words, place + length, sign);
  }

  private static boolean goesOn(List<Word> words, int place, String sign) {
    return place < words.size()
        && words.get(place).digits() > 0
        && words.get(place).before().equals(sign);
  }
}
