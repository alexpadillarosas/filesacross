package com.filesacross.transfers.requests;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.transfers.requests.SearchedWords.Fit;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Which names fit the words that somebody typed, and how well (Story 5.8, G-28). */
class SearchedWordsTest {

  /** Now, before, and the Old Practice, as the database gives them. */
  private static final String NAMES =
      String.join(SearchedWords.BETWEEN, "zoe anne marie obrien", "smith jones", "harbour 2000");

  private static Optional<Integer> rank(String typed) {
    return SearchedWords.of(typed).fit(NAMES).map(Fit::rank);
  }

  @ParameterizedTest
  @CsvSource({
    // As whole words, in any order and in several of the names.
    "zoe, 0",
    "obrien zoe, 0",
    "smith harbour, 0",
    "2000, 0",
    // As parts. One or two letters count only where a word begins.
    "bri, 1",
    "zoe obr, 1",
    "o brien, 1",
    "jo, 1",
    "z, 1",
    // Written together, which is no mistake.
    "annemarie, 1",
    "zoeann, 1",
    "smithjones, 1",
    "harbour2000, 1",
    // One mistake, and two.
    "obrian, 3",
    "zoe obrian, 3",
    "obrian smiht, 4",
    "jnes, 3"
  })
  void fits(String typed, int rank) {
    assertThat(rank(typed)).hasValue(rank);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        // One word that fits nowhere is enough.
        "zoe taylor",
        // Too short for a mistake, in what was typed or in the name.
        "zoi",
        "zooe",
        // Two mistakes in a short word.
        "abrian",
        // Inside of a word, but too short.
        "en",
        // Another number.
        "2001",
        "harbour 200x",
        // The end of one name and the beginning of the next.
        "obriensmith",
        // Written together, but from inside of a word.
        "nnemarie",
        "nemar",
        "jonesharbour"
      })
  void doesNotFit(String typed) {
    assertThat(rank(typed)).isEmpty();
  }

  @Test
  void longWordsMayHaveTwoMistakes() {
    var words = " maximiliana |  | dune clinic ";
    assertThat(SearchedWords.of("maksimiliana").fit(words)).contains(new Fit(4, false));
    assertThat(SearchedWords.of("maksimilianna").fit(words)).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "smith, true",
    // Only like it, and like nothing else.
    "smiht, true",
    "zoe jones, true",
    "zoe, false",
    "harbour, false",
    // The name now has it as well, or as much like it.
    "adams, false",
    "adans, false"
  })
  void sayWhetherOnlyThePreviousNameHasOne(String typed, boolean isOnly) {
    var names = "zoe adams | smith jones adams | harbour";
    assertThat(SearchedWords.of(typed).fit(names).orElseThrow().isByPreviousName())
        .isEqualTo(isOnly);
  }

  /** Four letters, although Java keeps the first one as two characters. */
  @Test
  void aRareLetterIsOneLetter() {
    var names = "\ud842\udfb7田太郎 |  | ";
    assertThat(SearchedWords.of("吉田太郎").fit(names)).contains(new Fit(3, false));
    assertThat(SearchedWords.of("\ud842\udfb7太郎").length()).isEqualTo(3);
    assertThat(SearchedWords.of("\ud842\udfb7太郎").fit(names)).isEmpty();
  }

  @Test
  void eachWordCountsOnce() {
    assertThat(SearchedWords.of("zoe zoe  anne").words()).containsExactly("zoe", "anne");
    assertThat(SearchedWords.of("").words()).isEmpty();
    assertThat(SearchedWords.of("zoe anne").length()).isEqualTo(7);
  }
}
