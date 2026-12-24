package com.filesacross.core.signin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class EmailAddressTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "robin@clinic.example",
        " Robin@Clinic.EXAMPLE ",
        "ROBIN@CLINIC.EXAMPLE",
        "\u00a0robin@clinic.example\u200b",
        "\ufeff\u2007robin@clinic.example\u0000\u202c"
      })
  void capitalsAndSpacesAroundItDoNotMatter(String typed) {
    assertThat(EmailAddress.of(typed)).contains(new EmailAddress("robin@clinic.example"));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {
        "",
        "robin",
        "robin@clinic",
        "@clinic.example",
        "robin@.example",
        "robin@clinic..example",
        "robin@clinic.example.",
        "ro bin@clinic.example",
        "robin@clinic@clinic.example",
        "robin\u0000@clinic.example",
        "ro\u200bbin@clinic.example",
        "robin@cli\u00a0nic.example",
        "robin@clinic.exam\u00adple",
        "robin@\ufeffclinic.example"
      })
  void refusesWhatIsNoAddress(String typed) {
    assertThat(EmailAddress.of(typed)).isEmpty();
  }

  @Test
  void refusesAVeryLongOne() {
    var end = "@clinic.example";
    assertThat(EmailAddress.of("a".repeat(64) + end)).isPresent();
    assertThat(EmailAddress.of("a".repeat(65) + end)).isEmpty();
    assertThat(EmailAddress.of("a@" + "b".repeat(250) + ".example")).isEmpty();
  }
}
