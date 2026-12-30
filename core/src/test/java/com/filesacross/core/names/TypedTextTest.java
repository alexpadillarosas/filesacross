package com.filesacross.core.names;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class TypedTextTest {

  @Test
  void keepsTheLinesAndNothingAroundThem() {
    assertThat(TypedText.clean("  Called   them. \r\n\tNobody there.\r Again\n\n\n\nlater \n\n"))
        .isEqualTo("Called them.\nNobody there.\nAgain\n\nlater");
  }

  @Test
  void knowsEveryLineEnd() {
    for (var end : List.of("\n", "\r", "\r\n", "\u000B", "\f", "\u0085", "\u2028", "\u2029")) {
      assertThat(TypedText.clean("One" + end + "Two")).isEqualTo("One\nTwo");
    }
  }

  @Test
  void isEmptyWhenNobodyCanSeeAnything() {
    for (var typed : List.of("", " ", " \n\t\r\n ", "\u200B\n\u00AD", "\u00A0\u3000", "\0")) {
      assertThat(TypedText.clean(typed)).isEmpty();
    }
    assertThat(TypedText.clean(null)).isEmpty();
  }

  /** Characters that turn the order of what follows, and one that no database takes. */
  @Test
  void leavesOutWhatNobodySees() {
    assertThat(TypedText.clean("\u202Eab\u2066c\u0000d")).isEqualTo("abc d");
    assertThat(TypedText.clean("a\uD800b")).isEqualTo("a b");
  }

  @Test
  void leavesEverythingElseAsItIs() {
    var text = "<script>alert(1)</script> & \"O'Neil\"\n\u0635\u0628\u0627\u062D \uD83D\uDCDE";
    assertThat(TypedText.clean(text)).isEqualTo(text);
  }

  /** A family, a heart of two parts, a digit in a box, and a Persian word. */
  @Test
  void keepsWhatJoinsCharacters() {
    for (var text :
        List.of(
            "\uD83D\uDC69\u200D\uD83D\uDC69\u200D\uD83D\uDC67",
            "\u2764\uFE0F\u200D\uD83D\uDD25",
            "1\uFE0F\u20E3",
            "\u0645\u06CC\u200C\u062E\u0648\u0627\u0647\u0645")) {
      assertThat(TypedText.clean("  " + text + " \n")).isEqualTo(text);
    }
  }

  /** They would hide something, or make an empty note look like one. */
  @Test
  void leavesOutJoinersWithNothingToJoin() {
    for (var joiner : List.of("\u200C", "\u200D", "\uFE00", "\uFE0F")) {
      assertThat(TypedText.clean(joiner)).isEmpty();
      assertThat(TypedText.clean((joiner + " \n").repeat(3))).isEmpty();
      assertThat(TypedText.clean("a " + joiner + "b")).isEqualTo("a b");
      assertThat(TypedText.clean(joiner + "a\n" + joiner + "b")).isEqualTo("a\nb");
    }
    assertThat(TypedText.clean("a" + "\u200D".repeat(50) + "b")).isEqualTo("a\u200Db");
    assertThat(TypedText.clean("a" + "\uFE0F\u200D".repeat(50))).isEqualTo("a\uFE0F\u200D");
  }

  /** Such as an emoji that is newer than this Java. */
  @Test
  void keepsACharacterThatItDoesNotKnow() {
    var unknown = 0x378;
    assertThat(Character.getType(unknown)).isEqualTo(Character.UNASSIGNED);
    var text = "a" + Character.toString(unknown) + "b";
    assertThat(TypedText.clean(text)).isEqualTo(text);
    // These never become characters.
    assertThat(TypedText.clean("a\uFFFEb\uFDD0c")).isEqualTo("a b c");
  }

  @Test
  void leavesOutWhatTurnsTheDirection() {
    for (var control :
        "\u061C\u200E\u200F\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069".split("")) {
      assertThat(TypedText.clean("a" + control + "b")).isEqualTo("ab");
    }
  }

  /** As long as a request can be, and it takes no time. */
  @Test
  void isQuick() {
    assertThat(TypedText.clean(" \n".repeat(500_000) + "a")).isEqualTo("a");
  }
}
