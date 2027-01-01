package com.filesacross.transfers.filecheck;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Finds one date in a text, in the ways in which Australians write it: day, month and year as
 * numbers, the month as an English word, and the order of computers (1980-02-01). Never in the
 * American order, never with a year of two digits, and never as a part of something longer: "9
 * March" isn't in "19 March".
 */
final class WrittenDates {

  /** From the first digit to behind the last one. */
  record Place(int start, int end) {}

  private static final List<String> MONTHS =
      List.of(
          "january",
          "february",
          "march",
          "april",
          "may",
          "june",
          "july",
          "august",
          "september",
          "october",
          "november",
          "december");

  /** Between two parts of a date with a word in it, such as ". " or ", ". */
  private static final int LONGEST_BREAK = 5;

  private static final int NONE = -1;

  private final String text;
  private final LocalDate date;
  private final String month;

  /**
   * @param text decomposed and in small letters, as {@link Words}
   */
  private WrittenDates(String text, LocalDate date) {
    this.text = text;
    this.date = date;
    this.month = MONTHS.get(date.getMonthValue() - 1);
  }

  /** In the order of their places. No two of them overlap. */
  static List<Place> in(String text, LocalDate date) {
    return new WrittenDates(text, date).all();
  }

  private List<Place> all() {
    var found = new ArrayList<Place>();
    var at = 0;
    while (at < text.length()) {
      if (!isDigit(at)) {
        at++;
        continue;
      }
      var end = digitsFrom(at);
      var last = end(at, end);
      if (last == NONE) {
        at = end;
      } else {
        found.add(new Place(at, last));
        at = last;
      }
    }
    return found;
  }

  /** Where the date ends that begins with these digits, or nowhere. */
  private int end(int start, int end) {
    if (isNumber(start, end, 4, 4, date.getYear())) {
      return isPartOfMore(start, false) ? NONE : ofComputers(end);
    }
    if (!isNumber(start, end, 1, 2, date.getDayOfMonth())) {
      return NONE;
    }
    // A day of one digit can be the second one of another day whose digits stand apart.
    var isShort = end - start == 1;
    if (isPartOfMore(start, isShort)) {
      return NONE;
    }
    var numbers = ofNumbers(start, end);
    return numbers == NONE ? withWord(end) : numbers;
  }

  /** 1980-02-01. */
  private int ofComputers(int afterYear) {
    if (!isDash(afterYear)) {
      return NONE;
    }
    var afterMonth = digitsFrom(afterYear + 1);
    if (!isNumber(afterYear + 1, afterMonth, 2, 2, date.getMonthValue()) || !isDash(afterMonth)) {
      return NONE;
    }
    var last = digitsFrom(afterMonth + 1);
    return isNumber(afterMonth + 1, last, 2, 2, date.getDayOfMonth()) && !goesOn(last)
        ? last
        : NONE;
  }

  /** 1/2/1980, 01.02.1980, 1-2-1980, 1 2 1980. The same sign stands at both places. */
  private int ofNumbers(int start, int afterDay) {
    var month = afterBreak(afterDay);
    var sign = signIn(afterDay, month);
    if (month == NONE || sign == ' ' && isPartOfMore(start, true)) {
      return NONE;
    }
    var afterMonth = digitsFrom(month);
    if (!isNumber(month, afterMonth, 1, 2, date.getMonthValue())) {
      return NONE;
    }
    var year = afterBreak(afterMonth);
    if (year == NONE || signIn(afterMonth, year) != sign) {
      return NONE;
    }
    var last = digitsFrom(year);
    if (!isNumber(year, last, 4, 4, date.getYear()) || goesOn(last)) {
      return NONE;
    }
    var next = blanksFrom(last);
    return sign == ' ' && next < text.length() && Character.isDigit(text.charAt(next))
        ? NONE
        : last;
  }

  /** Behind one sign with blanks around it, or behind blanks alone. Nowhere without either. */
  private int afterBreak(int at) {
    var next = blanksFrom(at);
    if (next < text.length() && (isSign(next) || isDash(next))) {
      next = blanksFrom(next + 1);
    }
    return next == at ? NONE : next;
  }

  private char signIn(int from, int to) {
    for (var at = from; at < to; at++) {
      if (isDash(at)) {
        return '-';
      }
      if (isSign(at)) {
        return text.charAt(at);
      }
    }
    return ' ';
  }

  /** 1 February 1980, 1st of Feb. 1980, 1-Feb-1980. */
  private int withWord(int afterDay) {
    var at = afterDay;
    if (isOneOf(at, wordFrom(at), "st", "nd", "rd", "th")) {
      at = wordFrom(at);
    }
    at = breakFrom(at);
    if (isOneOf(at, wordFrom(at), "of")) {
      at = breakFrom(wordFrom(at));
    }
    var end = wordFrom(at);
    var isIt =
        isOneOf(at, end, month, month.substring(0, 3))
            || date.getMonthValue() == 9 && isOneOf(at, end, "sept");
    if (!isIt) {
      return NONE;
    }
    var year = breakFrom(end);
    var last = digitsFrom(year);
    return isNumber(year, last, 4, 4, date.getYear()) && !goesOn(last) ? last : NONE;
  }

  private boolean isOneOf(int from, int to, String... words) {
    for (var word : words) {
      if (word.length() == to - from && text.startsWith(word, from)) {
        return true;
      }
    }
    return false;
  }

  /** Behind what can stand between two parts, also the end of a line. */
  private int breakFrom(int from) {
    var at = from;
    while (at < text.length()
        && at - from < LONGEST_BREAK
        && (Character.isWhitespace(text.charAt(at))
            || text.charAt(at) == ','
            || isSign(at)
            || isDash(at))) {
      at++;
    }
    return at;
  }

  private int wordFrom(int from) {
    var at = from;
    while (at < text.length() && Character.isLetter(text.charAt(at))) {
      at++;
    }
    return at;
  }

  private int digitsFrom(int from) {
    var at = from;
    while (isDigitAt(at)) {
      at++;
    }
    return at;
  }

  private int blanksFrom(int from) {
    var at = from;
    while (at < text.length() && isBlank(at)) {
      at++;
    }
    return at;
  }

  /** Whether more digits of the same number or date stand before this place. */
  private boolean isPartOfMore(int start, boolean isApart) {
    if (start > 1 && (isSign(start - 1) || isDash(start - 1)) && isDigit(start - 2)) {
      return true;
    }
    if (start > 0 && isDigit(start - 1)) {
      return true;
    }
    var at = start - 1;
    while (isApart && at >= 0 && isBlank(at)) {
      at--;
    }
    // What nobody can name is often the dot before a line of a list, when it stands alone.
    return at >= 0 && Character.isDigit(text.charAt(at));
  }

  /** Whether the number or date goes on behind this place. */
  private boolean goesOn(int end) {
    return end < text.length() && (isSign(end) || isDash(end)) && isDigitAt(end + 1);
  }

  private boolean isNumber(int from, int to, int fewest, int most, int expected) {
    if (to - from < fewest || to - from > most) {
      return false;
    }
    var number = 0;
    for (var at = from; at < to; at++) {
      var digit = text.charAt(at) - '0';
      if (digit < 0 || digit > 9) {
        return false;
      }
      number = number * 10 + digit;
    }
    return number == expected;
  }

  private boolean isDigitAt(int at) {
    return at < text.length() && isDigit(at);
  }

  /**
   * Also those of other alphabets, and what nobody can name, so that nothing is taken for the end
   * of a number.
   */
  private boolean isDigit(int at) {
    return Character.isDigit(text.charAt(at)) || Words.isUnknown(text.charAt(at));
  }

  private boolean isSign(int at) {
    var one = text.charAt(at);
    return one == '/' || one == '.';
  }

  private boolean isDash(int at) {
    return at < text.length() && TextSearch.isDash(text.charAt(at));
  }

  private boolean isBlank(int at) {
    var one = text.charAt(at);
    return one == ' ' || one == '\t';
  }
}
