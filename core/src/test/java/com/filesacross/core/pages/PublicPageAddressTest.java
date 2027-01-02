package com.filesacross.core.pages;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.details.AustralianState;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** ADDRESS_WRONG: what an address can be, and what is proposed instead. */
class PublicPageAddressTest {

  /** Invented ones. Those that the product really says are in PublicPageOfPracticeTest. */
  private static final ReservedAddresses RESERVED =
      new ReservedAddresses(
          new PublicBodies() {
            @Override
            public List<String> insideWords() {
              return List.of("medicare", "mygov", "myhealthrecord", "healthdirect");
            }

            @Override
            public List<String> atTheStartOfWords() {
              return List.of("acthealth");
            }

            @Override
            public List<String> wholeWords() {
              return List.of("ndis");
            }
          });

  private static final String NAME = "Dr. Zoë O'Brien & Partners (Family Health)";

  private static String first(String typed, String name, AustralianState state) {
    return proposals(typed, name, state, 0).getFirst();
  }

  private static List<String> proposals(
      String typed, String name, AustralianState state, int round) {
    var base = PublicPageAddress.baseOf(typed, name, RESERVED);
    return PublicPageAddress.proposals(base, state, round, RESERVED);
  }

  @ParameterizedTest
  @ValueSource(strings = {"abc", "a1b", "24-7-care", "high-street-clinic", "1st"})
  void canBeLikeThis(String address) {
    assertThat(PublicPageAddress.hasShape(address)).isTrue();
    assertThat(PublicPageAddress.hasShape("a".repeat(60))).isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "", "ab", "123", "1-2-3", "Clinic", "zoë", "a--b", "-abc", "abc-", "a b c", "abc/", "a.b.c",
        "a_b", "сlinic", "abc\n", "%61bc"
      })
  void cannotBeLikeThis(String address) {
    assertThat(PublicPageAddress.hasShape(address)).isFalse();
    assertThat(PublicPageAddress.hasShape("a".repeat(61))).isFalse();
    assertThat(PublicPageAddress.hasShape("a".repeat(100_000))).isFalse();
  }

  @Test
  void capitalsCountOnlyWhenItIsOpened() {
    assertThat(PublicPageAddress.opened("High-STREET")).contains("high-street");
    // The sign for kelvin, and a capital i with a dot: both turn into other letters elsewhere.
    assertThat(PublicPageAddress.opened("\u212Aingsway")).isEmpty();
    assertThat(PublicPageAddress.opened("cl\u0130nic")).isEmpty();
    assertThat(PublicPageAddress.opened(null)).isEmpty();
    assertThat(PublicPageAddress.opened("a".repeat(61))).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "high-street, highstreet",
    "mill-clinic, m1ll-cl1n1c",
    "moon-health, m00n-health",
    "modern-care, modem-care",
    "ivy-lane, lvy-lane"
  })
  void looksTheSame(String one, String other) {
    assertThat(PublicPageAddress.likeness(one)).isEqualTo(PublicPageAddress.likeness(other));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "admin",
        "adm1n",
        "the-admin-clinic",
        "log-in",
        "my-gov",
        "clinic-mygov",
        "my-health-record",
        "health-d1rect-sydney",
        "filesacross",
        "files-across",
        "myfilesacrossclinic",
        "f1lesacr0ss-help-desk",
        "docsharevault-two",
        "medicare",
        "privacy",
        "sign-in",
        "s1gnin-here",
        "my-account",
        "security-clinic",
        // Names of others: inside a word, where one begins, and as whole words.
        "mymedicareonline",
        "healthdirections",
        "act-health",
        "acthealthonline",
        "nd-is"
      })
  void isReserved(String address) {
    assertThat(RESERVED.isIn(address)).isTrue();
  }

  /** Only a part of a longer word, or other words together. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "administration",
        "helpful-clinic",
        "capital-health",
        "supportive-care",
        "accountants-street",
        "securo",
        "impacthealth",
        "dr-mendis",
        "comedic-area"
      })
  void isNotReserved(String address) {
    assertThat(RESERVED.isIn(address)).isFalse();
  }

  @ParameterizedTest
  @CsvSource(
      nullValues = "-",
      value = {
        // The name.
        "-, Dr Lee, NSW, dr-lee",
        "-, Ed's Clinic, NSW, eds-clinic",
        "-, Ed’s & Jo’s, NSW, eds-and-jos",
        "-, Zoë Čapek-Müller, NSW, zoe-capek-muller",
        "-, Ａｂｃ Ｃｌｉｎｉｃ, NSW, abc-clinic",
        "-, 好医生, VIC, practice",
        "-, !!!, -, practice",
        "-, 24 7, NSW, practice-24-7",
        "-, Ab, NSW, ab-nsw",
        "-, Ab, -, ab-2",
        "-, Medicare Help Clinic, NSW, clinic",
        "-, My Gov, QLD, practice",
        "-, FilesAcross, QLD, practice",
        // What was typed, as long as it says something.
        "High Street, Dr Lee, NSW, high-street",
        "HIGH--STREET/, Dr Lee, NSW, high-street",
        "Zoë, Dr Lee, NSW, zoe",
        "сlinic, Dr Lee, NSW, dr-lee",
        "???, Dr Lee, NSW, dr-lee",
        "admin, Dr Lee, NSW, dr-lee",
        "admin-clinic, Dr Lee, NSW, clinic",
        "ab, Dr Lee, SA, ab-sa"
      })
  void proposes(String typed, String name, AustralianState state, String proposal) {
    assertThat(first(typed, name, state)).isEqualTo(proposal);
  }

  @Test
  void cutsAtAHyphen() {
    assertThat(first(null, "Bright ".repeat(12), AustralianState.NSW))
        .isEqualTo("bright-bright-bright-bright-bright-bright-bright-bright");
    assertThat(first("x".repeat(100), NAME, AustralianState.NSW)).isEqualTo("x".repeat(60));
  }

  @Test
  void goesOnWithTheStateAndThenWithNumbers() {
    assertThat(PublicPageAddress.proposals("dr-lee", AustralianState.TAS, 0, RESERVED))
        .startsWith("dr-lee", "dr-lee-tas", "dr-lee-2", "dr-lee-3")
        .hasSize(102);
    assertThat(PublicPageAddress.proposals("dr-lee", null, 0, RESERVED))
        .startsWith("dr-lee", "dr-lee-2")
        .hasSize(101);
    assertThat(PublicPageAddress.proposals("dr-lee", null, 1, RESERVED)).startsWith("dr-lee-102");
  }

  /** Its only letters are at its end, where the number of a proposal comes. */
  @ParameterizedTest
  @CsvSource({"59, a", "50, -abcdefgh", "56, -abc"})
  void somethingIsProposedInsteadOfDigitsWithLettersAtTheirEnd(int digits, String end) {
    var address = "1".repeat(digits) + end;
    assertThat(PublicPageAddress.hasShape(address)).isTrue();
    for (var state : new AustralianState[] {null, AustralianState.NSW}) {
      for (var round = 0; round < PublicPageAddress.ROUNDS; round++) {
        var numbered = "\\D+(-\\d+)?-" + (round == 0 ? 3 : round * 100 + 2);
        for (var all :
            List.of(
                proposals(address, "Dr Lee", state, round),
                proposals(null, address, state, round))) {
          assertThat(all)
              .hasSizeGreaterThanOrEqualTo(100)
              .allMatch(PublicPageAddress::hasShape)
              .noneMatch(address::equals)
              .anyMatch(one -> one.matches(numbered));
        }
      }
    }
  }

  /** Otherwise somebody would be told to take what is refused again. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "a",
        "1",
        "ß",
        "r-n",
        "my",
        "admin",
        "x-admin-x",
        "fil-es-across",
        "a-p-i",
        "he-admin-lp"
      })
  void everyProposalCanBeTaken(String typed) {
    for (var text : new String[] {typed, typed.repeat(70), (typed + " ").repeat(70)}) {
      for (var state : new AustralianState[] {null, AustralianState.ACT}) {
        for (var round : new int[] {0, 1, 99}) {
          assertThat(proposals(text, text, state, round))
              .isNotEmpty()
              .allMatch(PublicPageAddress::hasShape)
              .noneMatch(RESERVED::isIn);
        }
      }
    }
  }
}
