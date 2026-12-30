package com.filesacross.transfers.directory;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** What {@link Likeness} counts as a letter. Its rules are tested with the Directory. */
class LikenessTest {

  private static boolean areLike(String name, String other) {
    return Likeness.of(name, "nowra").isLike(Likeness.of(other, "nowra"));
  }

  /** Java keeps the first letter as two characters, so these would seem to have more of them. */
  @Test
  void aRareLetterIsOneLetter() {
    var rare = "\ud842\udfb7";
    // Four letters are too few for a mistake, and too few for the beginning of another word.
    assertThat(areLike(rare + "田" + rare + "郎", rare + "田" + rare + "子")).isFalse();
    assertThat(areLike(rare + "田" + rare + "郎", rare + "田" + rare + "郎子子")).isFalse();
    // Five are enough.
    assertThat(areLike(rare + "田太郎子", "吉田太郎子")).isTrue();
  }
}
