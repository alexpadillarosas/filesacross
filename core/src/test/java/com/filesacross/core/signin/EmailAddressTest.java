package com.filesacross.core.signin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
        "robin@\ufeffclinic.example",
        "<robin@clinic.example>",
        "Robin <robin@clinic.example>",
        "robin@clinic.example,kim@clinic.example",
        "robin,kim@clinic.example",
        "robin;kim@clinic.example",
        "robin:kim@clinic.example",
        "robin(kim)@clinic.example",
        "\"robin\"@clinic.example",
        "robin\\@clinic.example",
        "robin@[127.0.0.1]",
        ".robin@clinic.example",
        "robin.@clinic.example",
        "ro..bin@clinic.example",
        "zo\u00eb@clinic.example",
        "robin\u00b2@clinic.example",
        "robin@clinic_one.example",
        "robin@-clinic.example",
        "robin@clinic.example>",
        "robin@stra\u00dfe.example",
        "robin@clinic\u00b2.example",
        "robin@clinic\u3002example"
      })
  void refusesWhatIsNoAddress(String typed) {
    assertThat(EmailAddress.of(typed)).isEmpty();
  }

  /** The form for DNS, so that both ways of writing it are one address. */
  @ParameterizedTest
  @CsvSource({
    "robin@b\u00fccher.example, robin@xn--bcher-kva.example",
    "robin@B\u00dcCHER.example, robin@xn--bcher-kva.example",
    "robin@bu\u0308cher.example, robin@xn--bcher-kva.example",
    "robin@xn--bcher-kva.example, robin@xn--bcher-kva.example",
    "\uff52\uff4f\uff42\uff49\uff4e\uff20\uff43linic\uff0eexample, robin@clinic.example",
    "o'robin+x_1@clinic-1.example, o'robin+x_1@clinic-1.example"
  })
  void oneAddressIsWrittenInOneWay(String typed, String stored) {
    assertThat(EmailAddress.of(typed)).contains(new EmailAddress(stored));
  }

  @Test
  void refusesAPartThatIsTooLongForDns() {
    assertThat(EmailAddress.of("robin@" + "a".repeat(63) + ".example")).isPresent();
    assertThat(EmailAddress.of("robin@" + "a".repeat(64) + ".example")).isEmpty();
    // Only too long in the form for DNS.
    assertThat(EmailAddress.of("robin@" + "\u00fc".repeat(62) + ".example")).isEmpty();
  }

  @Test
  void refusesAVeryLongOne() {
    var end = "@clinic.example";
    assertThat(EmailAddress.of("a".repeat(64) + end)).isPresent();
    assertThat(EmailAddress.of("a".repeat(65) + end)).isEmpty();
    assertThat(EmailAddress.of("a@" + "b".repeat(250) + ".example")).isEmpty();
  }
}
