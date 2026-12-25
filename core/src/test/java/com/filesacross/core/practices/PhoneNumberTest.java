package com.filesacross.core.practices;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The numbers are among those that are kept free for invented people and businesses. */
class PhoneNumberTest {

  @ParameterizedTest
  @CsvSource({
    "0255501234, 0255501234",
    "(02) 5550 1234, 0255501234",
    "02-5550-1234, 0255501234",
    "02.5550.1234, 0255501234",
    "+61 2 5550 1234, 0255501234",
    "+61 (0)2 5550 1234, 0255501234",
    "0011 61 2 5550 1234, 0255501234",
    "0061 2 5550 1234, 0255501234",
    "0491 570 006, 0491570006",
    "+61 491 570 006, 0491570006",
    "1300 975 707, 1300975707",
    "+61 1300 975 707, 1300975707",
    "1800 160 401, 1800160401",
    "13 99 99, 139999"
  })
  void takesEachWayOfWriting(String typed, String digits) {
    assertThat(PhoneNumber.of(typed)).contains(new PhoneNumber(digits));
  }

  /** Other spaces, dashes, marks that nobody sees, and wide digits. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "\u202a(02)\u00a05550\u20091234\u202c",
        "02\u20115550\u20131234\u200b",
        "\uff0b\uff16\uff11 2 5550 1234",
        "\uff08\uff10\uff12\uff09\u300055501234\n"
      })
  void takesPastedText(String typed) {
    assertThat(PhoneNumber.of(typed)).contains(new PhoneNumber("0255501234"));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {
        "",
        " ",
        "5550 1234",
        "02 5550 123",
        "02 5550 12345",
        "02 5550 1234 ext 5",
        "05 550",
        "06 5550 1234",
        "02 0550 1234",
        "+1 202 555 0123",
        "+61 0 0 2 5550 1234",
        "+61 (0) 1300 975 707",
        "000",
        "reception",
        "\u0660\u0662\u0665\u0665\u0665\u0660\u0661\u0662\u0663\u0664"
      })
  void refusesWhatIsNoAustralianNumber(String typed) {
    assertThat(PhoneNumber.of(typed)).isEmpty();
    assertThat(PhoneNumber.of("0".repeat(5000))).isEmpty();
  }

  /** For a search, where a part is enough. */
  @ParameterizedTest
  @CsvSource({"'5550 12', 555012", "'(02) 55', 0255", "+61 2 55, 0255", "Nowra, Nowra", "'', ''"})
  void showsHowAPartIsDialled(String typed, String dialled) {
    assertThat(PhoneNumber.dialled(typed)).isEqualTo(dialled);
  }

  @Test
  void canNotBeMadeOfAnythingElse() {
    assertThatIllegalArgumentException().isThrownBy(() -> new PhoneNumber("02 5550 1234"));
  }
}
