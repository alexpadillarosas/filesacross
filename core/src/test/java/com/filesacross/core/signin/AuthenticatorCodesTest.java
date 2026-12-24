package com.filesacross.core.signin;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class AuthenticatorCodesTest {

  /** The secret of the examples in RFC 6238. */
  private static final byte[] SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

  private static final Instant NOW = Instant.ofEpochSecond(1_234_567_890);
  private static final long STEP = 1_234_567_890L / 30;

  /** RFC 6238, appendix B. Its codes have 8 digits, of which these are the last 6. */
  @ParameterizedTest
  @CsvSource({
    "59, 287082",
    "1111111109, 081804",
    "1111111111, 050471",
    "1234567890, 005924",
    "2000000000, 279037",
    "20000000000, 353130"
  })
  void areTheOnesOfTheStandard(long second, String code) {
    assertThat(AuthenticatorCodes.codeAt(SECRET, second / 30)).isEqualTo(code);
    assertThat(AuthenticatorCodes.stepOf(code, SECRET, Instant.ofEpochSecond(second)))
        .hasValue(second / 30);
  }

  @Test
  void theOneBeforeIsAcceptedAndNoOther() {
    assertThat(stepOf(STEP - 2)).isEmpty();
    assertThat(stepOf(STEP - 1)).hasValue(STEP - 1);
    assertThat(stepOf(STEP)).hasValue(STEP);
    assertThat(stepOf(STEP + 1)).isEmpty();
  }

  private static java.util.OptionalLong stepOf(long step) {
    return AuthenticatorCodes.stepOf(AuthenticatorCodes.codeAt(SECRET, step), SECRET, NOW);
  }

  @Test
  void canBeTypedInTwoGroups() {
    assertThat(AuthenticatorCodes.stepOf(" 005 924 ", SECRET, NOW)).hasValue(STEP);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {"", "5924", "0005924", "005925", "٠٠٥٩٢٤", "005924                          "})
  void anythingElseIsWrong(String typed) {
    assertThat(AuthenticatorCodes.stepOf(typed, SECRET, NOW)).isEmpty();
  }

  /** RFC 4648, section 10, without the padding. */
  @ParameterizedTest
  @CsvSource({
    "'', ''",
    "f, MY",
    "fo, MZXQ",
    "foo, MZXW6",
    "foob, MZXW6YQ",
    "fooba, MZXW6YTB",
    "foobar, MZXW6YTBOI"
  })
  void theSecretIsWrittenAsAppsExpectIt(String text, String expected) {
    assertThat(Base32.encode(text.getBytes(StandardCharsets.US_ASCII))).isEqualTo(expected);
  }
}
