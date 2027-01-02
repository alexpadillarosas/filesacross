package com.filesacross.transfers.requests;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.transfers.requests.WrongPublicForm.FormFault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** NAME_IS_TEXT: what a stranger can't type as a name. */
class StrangersNameTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Zoë Nguyễn",
        "O'Brien-St. John",
        "St.John Invented",
        "J.R.R. Example",
        "J.R.Example",
        "Dr. Kim Example Jr.",
        "Prof. Kim Example",
        "Example Bros. Medical",
        "Example & Sons Pty. Ltd.",
        "Example Pty.Ltd.",
        "Example Pty.Limited",
        "Example Co.Ltd",
        "Assoc.Prof Kim Example",
        "Assoc.Prof.Kim Example",
        "Medical Centre 2000",
        "1st Avenue Practice",
        "24 Hour Medical",
        "Practice (Example)",
        "St. Kilda",
        "Mt.Example",
        "Maria da Conceição dos Santos e Silva de Invented Example",
        "李小龍",
        // Exactly as many words as are allowed.
        "one two three four five six seven eight nine ten eleven twelve",
        // One full stop too many at the end is no sentence.
        "Kim Example."
      })
  void aNameIsAccepted(String name) {
    assertThat(StrangersName.faultInWords(name)).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "Kim 4912 3456 78, LIKE_NUMBER",
    "Clinic 0255501234, LIKE_NUMBER",
    "https://example, OTHER_SIGNS",
    "kim@invented, OTHER_SIGNS",
    "Is this right?, OTHER_SIGNS",
    "invented.example, LIKE_ADDRESS",
    "www.a.b, LIKE_ADDRESS",
    "Pay at invented.example now, LIKE_ADDRESS",
    "x.com, LIKE_ADDRESS",
    "pty.example, LIKE_ADDRESS",
    "example.co.uk, LIKE_ADDRESS",
    "INVENTED.COM.AU, LIKE_ADDRESS",
    "(invented.example), LIKE_ADDRESS",
    "invented.example., LIKE_ADDRESS",
    "invented\uFF0Eexample, LIKE_ADDRESS",
    "invented\u3002example, LIKE_ADDRESS",
    "Please pay first. Then sign, LIKE_SENTENCE",
    "one two three four five six seven eight nine ten eleven twelve thirteen, LIKE_SENTENCE"
  })
  void anythingElseIsRefused(String typed, FormFault fault) {
    assertThat(StrangersName.faultInWords(typed)).contains(fault);
  }

  @Test
  void onlySignsAndInitialsAreNeitherAnAddressNorASentence() {
    assertThat(StrangersName.faultInWords(".".repeat(100) + "a")).isEmpty();
    assertThat(StrangersName.faultInWords("a.".repeat(99) + "a")).isEmpty();
  }
}
