package com.filesacross.core.names;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PastedTest {

  @Test
  void takesAwayWhatNobodySeesAndMakesWideSignsPlain() {
    assertThat(Pasted.compact(" 12\u00a03\u200b\t\u2009456\u2060\ufeff")).isEqualTo("123456");
    assertThat(Pasted.compact("\uff11\uff12\u3000\uff0b\uff03")).isEqualTo("12+#");
  }

  @Test
  void nothingOrFarTooMuchIsEmpty() {
    assertThat(Pasted.compact(null)).isEmpty();
    assertThat(Pasted.compact(" \u200b")).isEmpty();
    assertThat(Pasted.compact("1".repeat(101))).isEmpty();
  }

  /** What is far too long was still typed, so it is not blank. */
  @Test
  void knowsWhetherAnythingWasTyped() {
    assertThat(Pasted.isBlank(null)).isTrue();
    assertThat(Pasted.isBlank("\u200b\u00a0 \n")).isTrue();
    assertThat(Pasted.isBlank("1".repeat(101))).isFalse();
  }
}
