package com.filesacross.core.names;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class TypedNameTest {

  /** Characters that show nothing, though some of them count as letters. */
  @ParameterizedTest
  @ValueSource(
      ints = {
        0xAD, 0x34F, 0x61C, 0x115F, 0x1160, 0x17B4, 0x180B, 0x200B, 0x200D, 0x2060, 0x2800, 0x3164,
        0xFE0F, 0xFEFF, 0xFFA0, 0xE0001, 0xE0100
      })
  void whatShowsNothingIsRemoved(int unseen) {
    var sign = Character.toString(unseen);
    assertThat(TypedName.clean(sign + "Invented Cli" + sign + "nic" + sign))
        .isEqualTo("Invented Clinic");
    assertThat(TypedName.isMissing(TypedName.clean(sign + " " + sign))).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "-", "...", "\u0301", "&"})
  void withoutALetterOrDigitItNamesNobody(String name) {
    assertThat(TypedName.isMissing(name)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"A", "7", "O'Neill & Sons", "診療所", "Zoë"})
  void anyOtherNameStaysAsItIs(String name) {
    assertThat(TypedName.isMissing(name)).isFalse();
    assertThat(TypedName.clean(name)).isEqualTo(name);
  }

  @ParameterizedTest
  @CsvSource({
    "Invented Clinic 24/7, false",
    "Zoe\u0308, false",
    "Клиника, false",
    "診療所ひかり, false",
    "42, false",
    "Invented Cl\u0456nic, true",
    "\u0391lpha, true",
    "Invented 診療所, true"
  })
  void mixedAlphabetsAreNoticed(String name, boolean mixed) {
    assertThat(Alphabets.areMixedIn(name)).isEqualTo(mixed);
  }
}
