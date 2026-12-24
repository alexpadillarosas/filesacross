package com.filesacross.core.details;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class ColourTest {

  @ParameterizedTest
  @ValueSource(strings = {"#5b3cc4", "5B3CC4", " # 5b3cc4 ", "\u200b\uff03\uff15b3cc4\u00a0"})
  void takesEachWayOfWriting(String typed) {
    assertThat(Colour.of(typed)).contains(new Colour("#5b3cc4"));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "#", "#fff", "#5b3cc", "#5b3cc4ff", "##5b3cc4", "#5b3cg4", "purple"})
  void refusesWhatIsNoColour(String typed) {
    assertThat(Colour.of(typed)).isEmpty();
  }

  @Test
  void canNotBeMadeOfAnythingElse() {
    assertThatIllegalArgumentException().isThrownBy(() -> new Colour("5b3cc4"));
  }
}
