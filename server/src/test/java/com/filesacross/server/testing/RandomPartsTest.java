package com.filesacross.server.testing;

import static com.filesacross.server.testing.RandomParts.withoutIds;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RandomPartsTest {

  private static final String ID = "19610491-1970-4984-a027-555099991961";
  private static final String HASH = "1961".repeat(16);

  @Test
  void idsAndHashesGo() {
    assertThat(withoutIds(ID)).isEqualTo("(random)");
    assertThat(withoutIds("patient-" + ID + ": \\x" + HASH + "."))
        .isEqualTo("patient-(random): \\x(random).");
    assertThat(withoutIds(ID + ID + "/" + HASH)).isEqualTo("(random)(random)/(random)");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "1961",
        "1961-04-23",
        "23/04/1961",
        "0491570156",
        "0491 570 156",
        "(02) 5550 1199",
        "zoe@patient.example"
      })
  void whatIsBesideOrJoinedToAnIdStays(String detail) {
    for (var between : new String[] {"", " ", "-", "_", ":", "\"", "/"}) {
      assertThat(withoutIds(ID + between + detail)).isEqualTo("(random)" + between + detail);
      assertThat(withoutIds(detail + between + ID)).isEqualTo(detail + between + "(random)");
      assertThat(withoutIds(ID + between + detail + between + ID)).contains(detail);
      for (var other : new String[] {" ", "\"", "/"}) {
        assertThat(withoutIds(detail + other + HASH + other + detail))
            .isEqualTo(detail + other + "(random)" + other + detail);
      }
    }
  }

  @Test
  void whatOnlyLooksLikeOneStays() {
    for (var text :
        new String[] {
          ID.substring(1, 36),
          ID.substring(0, 35),
          ID.replace("-", ""),
          HASH.substring(1),
          HASH + "1",
          "2026-12-24T01:01:30.196119Z",
          "1961-0491-1970-1984-2027"
        }) {
      assertThat(withoutIds(text)).as(text).isEqualTo(text);
    }
  }
}
