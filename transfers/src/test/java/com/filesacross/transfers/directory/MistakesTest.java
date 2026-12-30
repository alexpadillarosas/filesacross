package com.filesacross.transfers.directory;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** How far apart two words are (Stories 2.1 and 5.8). */
class MistakesTest {

  @ParameterizedTest
  @CsvSource({
    "john, john, 0",
    // Another letter, one missing, one more, and two that changed places.
    "john, jahn, 1",
    "john, jhn, 1",
    "john, johnn, 1",
    "john, jonh, 1",
    "john, joan, 1",
    "john, josh, 2",
    "nguyen, nugyne, 2",
    "john, '', 4",
    "\ud842\udfb7田太郎, 吉田太郎, 1",
    "\ud842\udfb7田太郎, 田太郎, 1"
  })
  void eachMistakeCountsOnce(String word, String other, int mistakes) {
    assertThat(Mistakes.between(word, other)).isEqualTo(mistakes);
    assertThat(Mistakes.between(other, word)).isEqualTo(mistakes);
  }
}
