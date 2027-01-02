package com.filesacross.core.settings;

import java.util.List;
import java.util.function.IntBinaryOperator;
import java.util.stream.IntStream;

/** Settings that make no sense together (G-34). All of them belong to the Super Admin. */
final class Contradictions {

  /** By the calendar, the shortest month. */
  private static final int SHORTEST_MONTH = 28;

  /**
   * @param fits gives 0 or less when a value of the first fits one of the second
   */
  private record Pair(Setting one, Setting other, IntBinaryOperator fits) {}

  private static final List<Pair> PAIRS =
      List.of(
          // The form would warn for less time than the setting says: never more than half of it.
          new Pair(
              Setting.SIGNING_WARNING, Setting.TABLET_IDLE, (warning, idle) -> 2 * warning - idle),
          new Pair(Setting.LINK_WARNING, Setting.LINK_IDLE, (warning, idle) -> 2 * warning - idle),
          // One browser would lock a link, or block its network, before it is blocked itself.
          new Pair(
              Setting.WRONG_EMAILED_CODE_TRIES,
              Setting.WRONG_LINK_CODES_BY_NETWORK,
              (browser, network) -> browser - network),
          new Pair(
              Setting.WRONG_EMAILED_CODE_TRIES,
              Setting.WRONG_LINK_CODES_UNTIL_LOCK,
              (browser, all) -> browser - all),
          new Pair(Setting.PHONE_IDLE, Setting.SIGNING_LONGEST, (idle, longest) -> idle - longest),
          // The practice would be warned as soon as something is signed.
          new Pair(
              Setting.REQUEST_WARNING,
              Setting.REQUEST_TO_SEND,
              (days, months) -> days + 1 - months * SHORTEST_MONTH),
          // Nobody would be reminded before it is too late.
          new Pair(
              Setting.CHANGE_REMINDER,
              Setting.CHANGE_TIME_OUT,
              (reminder, end) -> reminder + 1 - end),
          new Pair(
              Setting.RESET_LINKS_PER_PERSON,
              Setting.RESET_LINKS_PER_PRACTICE,
              (person, practice) -> person - practice),
          // One sending would be stopped by the limit of a day.
          new Pair(Setting.UPLOAD_SIZE, Setting.UPLOAD_SIZE_PER_DAY, (once, day) -> once - day),
          new Pair(Setting.UPLOAD_FILES, Setting.UPLOADS_PER_DAY, (once, day) -> once - day),
          // The first one would never be reached.
          new Pair(
              Setting.PAGE_CODES_PER_NETWORK,
              Setting.PAGE_CODES_PER_WIDE_NETWORK,
              (network, wide) -> network - wide),
          new Pair(
              Setting.PAGE_CODES_PER_WIDE_NETWORK,
              Setting.PAGE_CODES_OF_ALL,
              (wide, all) -> wide - all),
          new Pair(
              Setting.WRONG_PAGE_CODES_BY_NETWORK,
              Setting.WRONG_PAGE_CODES_BY_WIDE_NETWORK,
              (network, wide) -> network - wide),
          new Pair(
              Setting.PAGE_CODES_PER_PAGE, Setting.PAGE_CODES_OF_ALL, (page, all) -> page - all),
          new Pair(
              Setting.PAGE_CODES_PER_ADDRESS,
              Setting.PAGE_CODES_PER_ADDRESS_PER_DAY,
              (hour, day) -> hour - day),
          // Whoever comes back with a code that still works would find an empty form.
          new Pair(Setting.PAGE_CODE, Setting.PHONE_IDLE, (code, idle) -> code - idle));

  private Contradictions() {}

  /** The other settings that one must fit. */
  static List<Setting> partnersOf(Setting setting) {
    return PAIRS.stream()
        .filter(pair -> pair.one() == setting || pair.other() == setting)
        .map(pair -> pair.one() == setting ? pair.other() : pair.one())
        .toList();
  }

  static boolean fit(Setting setting, int value, Setting other, int otherValue) {
    return PAIRS.stream()
        .allMatch(pair ->
            pair.one() == setting && pair.other() == other
                ? pair.fits().applyAsInt(value, otherValue) <= 0
                : pair.one() != other
                    || pair.other() != setting
                    || pair.fits().applyAsInt(otherValue, value) <= 0);
  }

  /** Every value of a setting that fits what another one is now. There is always one. */
  static int[] fitting(Setting setting, Setting other, int otherValue) {
    return IntStream.rangeClosed(setting.lowest(), setting.highest())
        .filter(value -> fit(setting, value, other, otherValue))
        .toArray();
  }
}
