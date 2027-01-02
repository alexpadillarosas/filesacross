package com.filesacross.transfers.filecheck;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What is found in the text of one page (Story 4.4). */
class TextSearchTest {

  private static final LocalDate BIRTH = LocalDate.of(1984, 3, 9);
  private static final String NAME = "Zebedee Quillfeather";

  private static boolean isIn(String page) {
    return isIn(NAME, page);
  }

  private static boolean isIn(String name, String page) {
    return new TextSearch(new Wanted(name, null, BIRTH)).isIn(page);
  }

  private static boolean hasDate(LocalDate date, String text) {
    return !WrittenDates.in(text.toLowerCase(Locale.ROOT), date).isEmpty();
  }

  /** September also as "Sept". */
  private static Stream<DateTimeFormatter> ways() {
    Map<Long, String> sept =
        IntStream.rangeClosed(1, 12)
            .boxed()
            .collect(
                Collectors.toMap(
                    Integer::longValue,
                    month ->
                        month == 9 ? "Sept" : java.time.Month.of(month).name().substring(0, 3)));
    return Stream.concat(
        Stream.of(
                "dd/MM/uuuu",
                "d/M/uuuu",
                "dd.MM.uuuu",
                "d.M.uuuu",
                "dd-MM-uuuu",
                "d-M-uuuu",
                "dd MM uuuu",
                "d M uuuu",
                "d / M / uuuu",
                "d MMMM uuuu",
                "dd MMMM uuuu",
                "d MMMM, uuuu",
                "d'th' MMMM uuuu",
                "d'st of' MMMM uuuu",
                "dMMMuuuu",
                "d-MMM-uuuu",
                "d MMM. uuuu",
                "d MMM\nuuuu",
                "uuuu-MM-dd")
            .map(way -> DateTimeFormatter.ofPattern(way, Locale.US)),
        Stream.of(
            new DateTimeFormatterBuilder()
                .appendPattern("d ")
                .appendText(ChronoField.MONTH_OF_YEAR, sept)
                .appendPattern(" uuuu")
                .toFormatter(Locale.US)));
  }

  /** And no other day of the year is taken for it, whatever way it is written in. */
  @Test
  void everyDayIsFoundInEveryWayAndOnlyThatOne() {
    var days = IntStream.range(0, 366).mapToObj(LocalDate.of(1984, 1, 1)::plusDays).toList();
    for (var way : ways().toList()) {
      for (var day : days) {
        var text = "born " + way.format(day) + " in";
        assertThat(hasDate(day, text)).as(text).isTrue();
        for (var other :
            List.of(
                day.plusDays(1),
                day.plusDays(10),
                day.minusDays(10),
                day.plusDays(20),
                day.plusMonths(1),
                day.plusYears(1))) {
          assertThat(hasDate(other, text)).as(text + " " + other).isFalse();
        }
        if (day.getDayOfMonth() <= 12 && day.getDayOfMonth() != day.getMonthValue()) {
          var exchanged = LocalDate.of(1984, day.getDayOfMonth(), day.getMonthValue());
          assertThat(hasDate(exchanged, text)).as(text + " " + exchanged).isFalse();
        }
      }
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "9/3/1984",
        "DOB:09/03/1984",
        "(9.3.1984)",
        "9/3/1984.",
        "9/3/1984, 14/8/2025",
        "14/8/2025, 9/3/1984",
        "9\u00a0March\u00a01984",
        "9\u20133\u20131984",
        "9th of March, 1984",
        "9 MAR 1984",
        "9\nMarch\n1984",
        "born9/3/1984",
        "9/3/1984seen",
        "1. 9/3/1984",
        "Room 12, 9/3/1984",
        "Room 12 09/03/1984"
      })
  void theseAreTheDate(String text) {
    assertThat(isIn(NAME + " " + text)).as(text).isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "19 March 1984",
        "1 9 March 1984",
        "19/3/1984",
        "1 9/3/1984",
        "Room 12 9/3/1984",
        "9/3/19841",
        "29/3/1984",
        "9/3/84",
        "09 03 84",
        "3/9/1984",
        "March 9, 1984",
        "9/3-1984",
        "9 3/1984",
        "9/3/1984/5",
        "1/9/3/1984",
        "12 9 3 1984",
        "9 3 1984 7",
        "931984",
        "09031984",
        "9//3//1984",
        "1984-3-9",
        "1984-09-03",
        "11984-03-09",
        "1984-03-091",
        "1984/03/09",
        "9 Marche 1984",
        "9 Marc 1984",
        "9 March 19 84",
        "9 March at 1984",
        "0009/3/1984",
        "9/003/1984",
        "\u0661\u0669/3/1984",
        "9 May 1984",
        "\ufffd9/3/1984",
        "9/3/1984\ue001",
        ""
      })
  void theseAreNot(String text) {
    assertThat(isIn(NAME + " " + text)).as(text).isFalse();
  }

  @Test
  void aLeapDayIsADay() {
    var day = LocalDate.of(1984, 2, 29);
    assertThat(hasDate(day, "29/02/1984")).isTrue();
    assertThat(hasDate(day, "29 Feb 1984")).isTrue();
    assertThat(hasDate(day, "1/3/1984")).isFalse();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "ZEBEDEE QUILLFEATHER",
        "Quillfeather, Zebedee",
        "Z e b e d e e  Q u i l l f e a t h e r",
        "Zebedee Quill-\nfeather",
        "Zebedee\nQuillfeather",
        "ZebedeeQuillfeather",
        "Z\u00e9b\u00e9d\u00e9e Quillfeather",
        "Mr Zebedee Quillfeather",
        "(Zebedee Quillfeather)",
        "Re: Zebedee Quillfeather - seen today",
        "Re:Zebedee Quillfeather",
        "\uf0b7 Zebedee Quillfeather \uf0b7",
        "Zebedee Quill\u02bbfeather",
        "Zebedee Quill\u00adfeather",
        "\uff3a\uff45\uff42\uff45\uff44\uff45\uff45 Quillfeather"
      })
  void theseAreTheName(String text) {
    assertThat(isIn(text + " 9/3/1984")).as(text).isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Zebedee",
        "Quillfeather",
        "Zebedee John Quillfeather",
        "Zebedee Quillfeathers",
        "Zebedee Quillfeather's",
        "Azebedee Quillfeather",
        "Zebedee Quillfeather-Brown",
        "John-Zebedee Quillfeather",
        "Zebedee Quillfeather-\nBrown",
        "Zebedee Quillfeather\u2010Brown",
        "Zebedee Quilfeather",
        "Surname: Quillfeather First name: Zebedee",
        "Zebedee and Marigold Quillfeather",
        "Zebedee Quillfeather\ufffds",
        "Zebedee Quillfeather\ufffd",
        "Zebedee Quillfeather\ue000man",
        "Zebedee Quillfeather\udb80\udc00man",
        "Jo\ufffdZebedee Quillfeather",
        "Zebedee Qu\ufffdllfeather"
      })
  void theseAreNotTheName(String text) {
    assertThat(isIn(text + " 9/3/1984")).as(text).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"Jane", "J K", "Jo K", "Smith-Jones", "--", "A B C"})
  void tooLittleOfANameIsNeverFound(String name) {
    assertThat(new TextSearch(new Wanted(name, null, BIRTH)).canFind()).isFalse();
    assertThat(isIn(name, name + " 9/3/1984")).isFalse();
  }

  @Test
  void aNameOfBeforeCountsWhenItIsWhole() {
    var whole = new TextSearch(new Wanted(NAME, "Zebedee Thistle", BIRTH));
    assertThat(whole.isIn("Zebedee Thistle, 9 March 1984")).isTrue();
    var surname = new TextSearch(new Wanted(NAME, "Thistle", BIRTH));
    assertThat(surname.isIn("Marigold Thistle, 9 March 1984")).isFalse();
    assertThat(surname.isIn("Zebedee Thistle, 9 March 1984")).isFalse();
    assertThat(surname.isIn("Zebedee Quillfeather, 9 March 1984")).isTrue();
    for (var old : List.of("De Silva", "van der Berg", "O Brien")) {
      var two = new TextSearch(new Wanted("Nina Perera", old, BIRTH));
      assertThat(two.isIn("Kamala " + old + ", 9 March 1984")).as(old).isFalse();
      assertThat(two.isIn("Nina " + old + ", 9 March 1984")).as(old).isFalse();
      assertThat(two.isIn("Nina Perera, 9 March 1984")).as(old).isTrue();
    }
    var full = new TextSearch(new Wanted("Nina Perera", "Nina De Silva", BIRTH));
    assertThat(full.isIn("Nina De Silva, 9 March 1984")).isTrue();
  }

  @Test
  void aNameOfManyWordsIsFoundInItsOrder() {
    var name = "Anna Bea Cora Dora Emma Fina Gina Hanna Ina";
    assertThat(isIn(name, name + " 9/3/1984")).isTrue();
    assertThat(isIn(name, "Ina Anna Bea Cora Dora Emma Fina Gina Hanna 9/3/1984")).isFalse();
  }

  @Test
  void theDateIsCloseToTheName() {
    for (var far : List.of(0, 1, 299, 300)) {
      var between = " " + "x".repeat(far) + " ";
      assertThat(isIn(NAME + between + "9/3/1984")).as("%d", far).isTrue();
      assertThat(isIn("9/3/1984" + between + NAME)).as("%d", far).isTrue();
    }
    var between = " " + "x ".repeat(301);
    assertThat(isIn(NAME + between + "9/3/1984")).isFalse();
    assertThat(isIn("9/3/1984" + between + NAME)).isFalse();
    // Another one that is closer counts, wherever the first ones are.
    assertThat(isIn("9/3/1984" + between + NAME + between + "9/3/1984" + " or 9/3/1984")).isFalse();
    assertThat(isIn("9/3/1984" + between + NAME + between + NAME + " 9/3/1984")).isTrue();
  }

  /** What the search can't know, and why Staff still look (K12). */
  @Test
  void somebodyElseWithTheSameDateNearbyIsNotToldApart() {
    assertThat(isIn("Marigold Thistlewood, 9/3/1984, mother of Zebedee Quillfeather")).isTrue();
    assertThat(isIn("Marigold Thistlewood, 27/11/1951, mother of Zebedee Quillfeather")).isFalse();
  }

  @Test
  void aPageOfEqualShortWordsTakesNoTime() {
    var start = System.nanoTime();
    assertThat(isIn("an an an an an an an ana", "an ".repeat(16_000) + "9/3/1984")).isFalse();
    assertThat(isIn(NAME, "9/3/1984 ".repeat(6_000))).isFalse();
    assertThat(isIn(NAME, "9 ".repeat(25_000))).isFalse();
    assertThat(System.nanoTime() - start).isLessThan(5_000_000_000L);
  }
}
