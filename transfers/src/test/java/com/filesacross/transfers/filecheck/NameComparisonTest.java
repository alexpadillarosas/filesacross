package com.filesacross.transfers.filecheck;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What comes of comparing one person, or several, with the one of the Request (Story 4.4). */
class NameComparisonTest {

  private static final LocalDate BIRTH = LocalDate.of(1984, 3, 9);

  private static String compare(Wanted wanted, Object... namesAndDates) {
    var comparison = new Comparison(wanted);
    for (var at = 0; at < namesAndDates.length; at += 2) {
      comparison.add((String) namesAndDates[at], (LocalDate) namesAndDates[at + 1]);
    }
    try {
      return comparison.result().toString();
    } catch (RefusedException e) {
      assertThat(e.inner()).isNull();
      return e.why().toString();
    }
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          # the same, written otherwise
          Zebedee Quillfeather | | Zebedee Quillfeather | MATCHED
          Zebedee Quillfeather | | ZEBEDEE  QUILLFEATHER | MATCHED
          Zebedee Quillfeather | | Quillfeather, Zebedee | MATCHED
          Zoë Ångström | | Zoe Angstrom | MATCHED
          Søren Łukasz Đorđić | | Soren Lukasz Dordic | MATCHED
          Anne-Marie O'Brien | | O’Brien Annemarie | MATCHED
          Annemarie O Brien | | O'Brien, Anne-Marie | MATCHED
          Anne Marie OBrien | | O`Brien Anne-Marie | MATCHED
          Jan van der Berg | | VanDerBerg Jan | MATCHED
          Zebedee Quill\u200bfeather | | Zebedee Quillfeather | MATCHED
          Ann Ann Lee | | Lee Ann Ann | MATCHED
          'Ana Fa''asavalu' | | \u02bbAna Fa\u02bbasavalu | MATCHED
          Ana Fa\u02bcasavalu | | Ana Faasavalu | MATCHED
          Ana Fa\u2018asavalu | | Ana Fa\ua78casavalu | MATCHED
          王小明 | | 王小明 | MATCHED
          # the name of before
          Zebedee Quillfeather | Zebedee Thistle | Thistle Zebedee | MATCHED
          Zebedee Quillfeather | Thistle | Zebedee Thistle | DIFFERENT
          # only the surname of before, which others have, too
          Zebedee Quillfeather | Thistle | Thistle | DIFFERENT
          Nina Perera | De Silva | De Silva | DIFFERENT
          Nina Perera | De Silva | Kamala De Silva | DIFFERENT
          Nina Perera | De Silva | Nina De Silva | DIFFERENT
          Nina Perera | van der Berg | Vanderberg | DIFFERENT
          Nina Perera | Nina De Silva | De Silva, Nina | MATCHED
          '--' | De Silva | De Silva | DIFFERENT
          # only in part
          Zebedee Quillfeather | | Zebedee John Quillfeather | DIFFERENT
          Zebedee Quillfeather | | Zebedee J Quillfeather | DIFFERENT
          Zebedee John Quillfeather | | Zebedee Quillfeather | DIFFERENT
          Zebedee Quillfeather | | Zebedee Thistle | DIFFERENT
          Zebedee Quillfeather | | Zeb Quillfeather | DIFFERENT
          Zebedee Quillfeather | | Quillfeather | DIFFERENT
          Zebedee Quillfeather | | Zebedee Zebedee Quillfeather | DIFFERENT
          Ann Ann Lee | | Ann Lee | DIFFERENT
          Anne-Marie Lee | | Annemarie Brown | DIFFERENT
          Zebedee John Quillfeather | | Marigold John Brown | DIFFERENT
          Jürgen Müller | | Jurgen Mueller | DIFFERENT
          # more words than are put in order
          A1 B2 C3 D4 E5 F6 G7 H8 I9 | | A1 B2 C3 D4 E5 F6 G7 H8 I9 | MATCHED
          A1 B2 C3 D4 E5 F6 G7 H8 I9 | | B2 A1 C3 D4 E5 F6 G7 H8 I9 | DIFFERENT
          Aa Bb Cc Dd Ee Ff Gg Hh Ii | | Zebedee Quillfeather | NOT_FOUND
          # somebody else
          Zebedee Quillfeather | | Marigold Thistlewood | OTHER_PERSON
          Zebedee Quillfeather | Zebedee Thistle | Marigold Brown | OTHER_PERSON
          Zebedee Quillfeather | | Zebede Quilfeather | OTHER_PERSON
          Zebedee J Quillfeather | | Marigold J Thistlewood | OTHER_PERSON
          # nobody can tell
          Wang Xiaoming | | 王小明 | NOT_FOUND
          王小明 | | Wang Xiaoming | NOT_FOUND
          Zebedee Quillfeather | | '' | NOT_FOUND
          Zebedee Quillfeather | | '-- ' | NOT_FOUND
          Zebedee Quillfeather | | Z Q | NOT_FOUND
          John Smith | | J Smyth | NOT_FOUND
          J Smith | | John Smyth | NOT_FOUND
          John Smith | | K Smyth | OTHER_PERSON
          John Smith | J Brown | Jane Lee | NOT_FOUND
          Wang 王小明 | | Marigold Brown | NOT_FOUND
          Jane Ho | | Jane Ho\ufffdman | NOT_FOUND
          Jane Ho | | Jane Ho\ue000 | NOT_FOUND
          Jane Ho | | Marig\ufffdld Brown | NOT_FOUND
          '--' | | Zebedee Quillfeather | NOT_FOUND
          '--' | | '--' | NOT_FOUND
          """)
  void aNameIsComparedWithTheSameDate(String name, String previous, String found, String result) {
    assertThat(compare(new Wanted(name, previous, BIRTH), found, BIRTH)).isEqualTo(result);
  }

  @ParameterizedTest
  @ValueSource(strings = {"Zebedee Quillfeather", "Marigold Thistlewood", "", "王小明"})
  void theDateDecidesFirst(String found) {
    var wanted = new Wanted("Zebedee Quillfeather", null, BIRTH);
    assertThat(compare(wanted, found, BIRTH.plusDays(1))).isEqualTo("OTHER_PERSON");
    assertThat(compare(wanted, found, null)).isEqualTo("NOT_FOUND");
  }

  @Test
  void aNameOutOfAllMeasureIsAskedAbout() {
    var wanted = new Wanted("Zebedee Quillfeather", null, BIRTH);
    assertThat(compare(wanted, "Zebedee Quillfeather " + "x".repeat(179), BIRTH))
        .isEqualTo("DIFFERENT");
    assertThat(compare(wanted, "Zebedee Quillfeather " + "x".repeat(180), BIRTH))
        .isEqualTo("NOT_FOUND");
  }

  /** In both orders, because nobody knows which comes first in a file. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          Zebedee Quillfeather | Zebedee Quillfeather | MATCHED
          Zebedee Quillfeather | Zebedee Thistle | MATCHED
          Zebedee Quillfeather | Zebedee John Quillfeather | DIFFERENT
          Zebedee John Quillfeather | Zebedee J Quillfeather | DIFFERENT
          Zebedee Quillfeather | Barnaby Quillfeather | SEVERAL_PEOPLE
          Zebedee John Quillfeather | Barnaby Quillfeather | SEVERAL_PEOPLE
          Zebedee Quillfeather | Marigold Brown | SEVERAL_PEOPLE
          Marigold Brown | Barnaby Lee | OTHER_PERSON
          Zebedee Quillfeather | '' | NOT_FOUND
          """)
  void severalPeopleWithTheSameDate(String one, String other, String result) {
    var wanted = new Wanted("Zebedee Quillfeather", "Zebedee Thistle", BIRTH);
    assertThat(compare(wanted, one, BIRTH, other, BIRTH)).isEqualTo(result);
    assertThat(compare(wanted, other, BIRTH, one, BIRTH)).isEqualTo(result);
  }

  @Test
  void somebodyWithAnotherDateIsOneMore() {
    var wanted = new Wanted("Zebedee Quillfeather", null, BIRTH);
    var other = BIRTH.plusYears(1);
    assertThat(compare(wanted, "Zebedee Quillfeather", BIRTH, "Zebedee Quillfeather", other))
        .isEqualTo("SEVERAL_PEOPLE");
    assertThat(compare(wanted, "Marigold Lee", other, "Zebedee Brown", BIRTH))
        .isEqualTo("SEVERAL_PEOPLE");
    assertThat(compare(wanted, "Marigold Lee", other, "Zebedee Quillfeather", other))
        .isEqualTo("OTHER_PERSON");
  }

  @Test
  void theWeakestResultCounts() {
    var all = List.of(Compared.values());
    for (var one : all) {
      for (var other : all) {
        var comparison = new Comparison(new Wanted("Zebedee Quillfeather", null, BIRTH));
        comparison.add(one);
        comparison.add(other);
        assertThat(comparison.result())
            .isEqualTo(all.get(Math.min(all.indexOf(one), all.indexOf(other))));
      }
    }
    assertThat(all)
        .containsExactly(
            Compared.DIFFERENT, Compared.NOT_FOUND, Compared.NOT_READABLE, Compared.MATCHED);
    assertThat(new Comparison(new Wanted("Zebedee Quillfeather", null, BIRTH)).result())
        .isEqualTo(Compared.NOT_FOUND);
  }

  @Test
  void manyEqualWordsTakeNoTime() {
    var wanted = new Wanted("an an an an an an an an", null, BIRTH);
    assertThat(compare(wanted, "anananab ananab", BIRTH)).isEqualTo("OTHER_PERSON");
    assertThat(compare(wanted, "an an an an an an an ana", BIRTH)).isEqualTo("DIFFERENT");
  }

  @Test
  void nothingSaysANameByItself() {
    var wanted = new Wanted("Zebedee Quillfeather", null, BIRTH);
    assertThat(wanted.toString() + wanted.names())
        .doesNotContainIgnoringCase("zebedee")
        .doesNotContain("1984");
  }
}
