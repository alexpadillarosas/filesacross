package com.filesacross.transfers.pdf;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * One name in each alphabet that has more to it than one letter after the other: joined letters,
 * the direction, and accents. The numbers are those of the glyphs in our fonts, from left to right
 * on the paper. They come from hb-shape, a program of HarfBuzz that isn't a part of ours. Nobody
 * who reads these alphabets has looked at a PDF yet.
 */
class LettersTest {

  @ParameterizedTest
  @CsvSource({
    // Each letter in its form for the beginning, the middle or the end of a word.
    "ARABIC, محمد عبد الله, 85 70 72 8 3 29 316 16 49 3 29 78 26 79",
    // With points inside and below the letters.
    "HEBREW, דָּוִד לוי, 138 124 55 106 16 45 124 79 15 16",
    // Two of these signs stand before the letters that they are spoken after, and one is above.
    "DEVANAGARI, क्षितिज शर्मा, 551 90 545 71 63 3 85 80 31 506",
    // Signs above each other, of which the upper one is a smaller one.
    "THAI, ก้อย ปิ่น, 29 47 72 136 111 80 93 44 71"
  })
  void theLettersAreJoinedAndInTheirOrder(Alphabet alphabet, String name, String glyphs) {
    var line = Letters.lines(name, true, 100_000).getFirst();
    assertThat(line.text()).isEqualTo(name);
    assertThat(line.isPlain()).isFalse();
    assertThat(line.runs()).hasSize(1);
    var run = line.runs().getFirst();
    assertThat(run.alphabet()).isEqualTo(alphabet);
    assertThat(run.glyphs()).isEqualTo(numbers(glyphs));
    for (var glyph = 1; glyph < run.glyphs().size(); glyph++) {
      // A sign above or below can begin a little before its letter does.
      assertThat(run.x(glyph)).isGreaterThan(run.x(glyph - 1) - 250);
    }
  }

  /** The accent that has a letter of its own with the e, and has none with the x. */
  @Test
  void anAccentStandsOnItsLetter() {
    var run = Letters.lines("Zoe\u0301 x\u0301", true, 100_000).getFirst().runs().getFirst();
    assertThat(run.glyphs()).isEqualTo(numbers("61 82 171 3 91 2665"));
    assertThat(run.x(5) - run.x(4)).isBetween(529f, 541f);
    assertThat(run.width() - run.x(4)).isBetween(528f, 530f);
  }

  private static List<Integer> numbers(String numbers) {
    return Arrays.stream(numbers.split(" ")).map(Integer::valueOf).toList();
  }
}
