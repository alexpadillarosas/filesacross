package com.filesacross.core.checks;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ListingAddressTest {

  /** The same as in the database. */
  private static final String IN_DATABASE = "https://[a-z0-9-]+(\\.[a-z0-9-]+)+([/?#][!-~]*)?";

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          https://listing.example | https://listing.example
          HTTPS://Listing.Example/Practice?id=1&x=%20#Top | https://listing.example/Practice?id=1&x=%20#Top
          https://bücher.example/a | https://xn--bcher-kva.example/a
          https://listing.example/a b | -
          https://listing.example/züri/{1}[2]|https://listing.example/z%C3%BCri/%7B1%7D%5B2%5D
          https://listing.example/100%?q="a"<b>\\ | https://listing.example/100%25?q=%22a%22%3Cb%3E%5C
          https://listing.example/a#b#c | https://listing.example/a#b%23c
          https://listing.example/\uff41\uff0f1 | https://listing.example/%EF%BD%81%EF%BC%8F1
          https://listing.example/u\u0308 | https://listing.example/u%CC%88
          https://listing.example/a\u200bb?c=\u00add | https://listing.example/a%E2%80%8Bb?c=%C2%ADd
          https://listing.example/\ud83c\udfe5 | https://listing.example/%F0%9F%8F%A5
          https://0x7f.example/a | https://0x7f.example/a
          """)
  void isWrittenInOneWay(String typed, String stored) {
    var address = ListingAddress.of(typed).map(ListingAddress::value);
    assertThat(address.orElse("-")).isEqualTo(stored);
    address.ifPresent(value -> assertThat(value).matches(IN_DATABASE));
  }

  @Test
  void pastedTextIsCleaned() {
    assertThat(
            ListingAddress.of(
                "\u200b\u00a0\uff48ttps\uff1a//list\u00ading.example/a\u200b\ufeff\n"))
        .contains(new ListingAddress("https://listing.example/a"));
  }

  /** Only a public website, and never one that looks like another. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "listing.example",
        "http://listing.example",
        "javascript:alert(1)",
        "data:text/html,a",
        "https:listing.example",
        "https:///listing.example",
        "https://localhost/a",
        "https://192.0.2.1/a",
        "https://192.0.2.0x7f/a",
        "https://192.0.2.0X7F/a",
        "https://listing.0x",
        "https://listing.example\uff0fa",
        "https://[2001:db8::1]/a",
        "https://listing.example:8443/a",
        "https://listing.example@evil.example/a",
        "https://listing.example\\\\@evil.example/a",
        "https://listing..example",
        "https://listing.example\nhttps://evil.example"
      })
  void anythingElseIsNone(String typed) {
    assertThat(ListingAddress.of(typed)).isEmpty();
  }

  /** DNS allows 253 characters at most, however short each part is. */
  @Test
  void aWebsiteThatIsTooLongIsNone() {
    var longest = "a.".repeat(123) + "example";
    assertThat(ListingAddress.of("https://" + longest)).isPresent();
    assertThat(ListingAddress.of("https://a" + longest)).isEmpty();
  }

  @Test
  void nothingOrFarTooMuchIsNone() {
    assertThat(ListingAddress.of(null)).isEmpty();
    assertThat(ListingAddress.of("https://listing.example/" + "a".repeat(2000))).isEmpty();
    // It is short enough only before it is written for a link.
    assertThat(ListingAddress.of("https://listing.example/" + "ü".repeat(1900))).isEmpty();
  }
}
