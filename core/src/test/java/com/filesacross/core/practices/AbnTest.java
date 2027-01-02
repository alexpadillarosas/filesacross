package com.filesacross.core.practices;

import static com.filesacross.core.practices.AbnCheck.Fault.NOT_11_DIGITS;
import static com.filesacross.core.practices.AbnCheck.Fault.WRONG_CHECK_DIGITS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The numbers are invented: their nine digits after the check digits are far above any in use. */
class AbnTest {

  @ParameterizedTest
  @ValueSource(strings = {"47999999901", "28999999902", "98999999903", "79999999904"})
  void acceptsTheRightCheckDigits(String digits) {
    assertThat(Abn.check(digits)).isEqualTo(new Abn(digits));
  }

  /** ABN_SPACES. The last two hold spaces and marks that copied text can have. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "47 999 999 901",
        "  4 7999 99990 1\t",
        "47\u00a0999\u00a0999\u00a0901",
        "\u200b47\u2009999 999 901\n"
      })
  void takesSpacesAway(String typed) {
    assertThat(Abn.check(typed)).isEqualTo(new Abn("47999999901"));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {
        "",
        " ",
        "4799999990",
        "479999999011",
        "4799999990A",
        "47-999-999-901",
        "+4799999990",
        "\u0664\u0667999999901"
      })
  void refusesWhatIsNot11Digits(String typed) {
    assertThat(Abn.check(typed)).isEqualTo(NOT_11_DIGITS);
    assertThat(Abn.check("4".repeat(5000))).isEqualTo(NOT_11_DIGITS);
  }

  /** The last one has the right sum, but no ABN starts with 0. */
  @ParameterizedTest
  @ValueSource(
      strings = {"47999999902", "74999999901", "00000000000", "99999999999", "09999999903"})
  void refusesOtherCheckDigits(String typed) {
    assertThat(Abn.check(typed)).isEqualTo(WRONG_CHECK_DIGITS);
  }

  /** The nature of the check: each single wrong digit is noticed, whatever it is. */
  @Test
  void noticesEverySingleWrongDigit() {
    var right = "47999999901";
    for (var place = 0; place < right.length(); place++) {
      for (var digit = '0'; digit <= '9'; digit++) {
        if (digit != right.charAt(place)) {
          var typed = right.substring(0, place) + digit + right.substring(place + 1);
          assertThat(Abn.check(typed)).as(typed).isEqualTo(WRONG_CHECK_DIGITS);
        }
      }
    }
  }

  @Test
  void nothingElseCanBeAnAbn() {
    assertThatIllegalArgumentException().isThrownBy(() -> new Abn("47999999902"));
    assertThatIllegalArgumentException().isThrownBy(() -> new Abn("47 999 999 901"));
  }
}
