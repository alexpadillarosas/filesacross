package com.filesacross.transfers.requests;

import com.filesacross.core.names.TypedName;
import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.Optional;
import java.util.regex.Pattern;

/** The one check of a date that somebody typed. In Australia the day comes first. */
final class TypedDate {

  private static final String BETWEEN = " ?[/.\\p{Pd}\u2212 ] ?";

  /** Such as 14/3/1958, 14.03.1958 or 14 3 1958. A short year could be in either century. */
  private static final Pattern DAY_FIRST =
      Pattern.compile("([0-9]{1,2})" + BETWEEN + "([0-9]{1,2})" + BETWEEN + "([1-9][0-9]{3})");

  /** As the server itself writes it. */
  private static final Pattern YEAR_FIRST =
      Pattern.compile("([1-9][0-9]{3})-([0-9]{2})-([0-9]{2})");

  /** Nobody writes a day that long, and looking through more would take time. */
  static final int LONGEST = 100;

  private TypedDate() {}

  /**
   * Nothing when there is no such day.
   *
   * @param typed or null
   */
  static Optional<LocalDate> of(String typed) {
    if (typed == null || typed.length() > LONGEST) {
      return Optional.empty();
    }
    var plain = TypedName.clean(Normalizer.normalize(typed, Normalizer.Form.NFKC));
    var dayFirst = DAY_FIRST.matcher(plain);
    if (dayFirst.matches()) {
      return day(dayFirst.group(3), dayFirst.group(2), dayFirst.group(1));
    }
    var yearFirst = YEAR_FIRST.matcher(plain);
    return yearFirst.matches()
        ? day(yearFirst.group(1), yearFirst.group(2), yearFirst.group(3))
        : Optional.empty();
  }

  private static Optional<LocalDate> day(String year, String month, String day) {
    try {
      return Optional.of(
          LocalDate.of(Integer.parseInt(year), Integer.parseInt(month), Integer.parseInt(day)));
    } catch (DateTimeException _) {
      return Optional.empty();
    }
  }
}
