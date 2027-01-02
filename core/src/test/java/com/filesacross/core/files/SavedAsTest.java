package com.filesacross.core.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class SavedAsTest {

  @ParameterizedTest
  @CsvSource({
    "scan.JPEG, 7KQ-4TX-3.jpg",
    "scan.jpg, 7KQ-4TX-3.jpg",
    "scan.tiff, 7KQ-4TX-3.tif",
    "letter.PDF, 7KQ-4TX-3.pdf",
    "picture.png, 7KQ-4TX-3.png",
    "export.xml, 7KQ-4TX-3.xml",
    "all.zip, 7KQ-4TX-3.zip",
    "no ending, 7KQ-4TX-3.bin",
    "program.exe, 7KQ-4TX-3.bin"
  })
  void onlyTheKindOfWhatSomebodyTypedIsUsed(String typed, String name) {
    assertThat(SavedAs.of("7KQ-4TX", 1, 3, typed).name()).isEqualTo(name);
  }

  @ParameterizedTest
  @CsvSource({
    "1, 1, 7KQ-4TX-1.pdf",
    "2, 1, 7KQ-4TX-round2-1.pdf",
    "2147483647, 2147483647, 7KQ-4TX-round2147483647-2147483647.pdf"
  })
  void everyRoundAndNumberHasAName(int round, int number, String name) {
    assertThat(SavedAs.of("7KQ-4TX", round, number, "a.pdf").name()).isEqualTo(name);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"", "7KQ-4TX.pdf", "a-1.pdf", "7KQ-4TX-1.pdf\"", "7KQ-4TX-1.pdf\n", "../A-1.pdf"})
  void nothingElseIsAName(String name) {
    assertThatThrownBy(() -> new SavedAs(name)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aReferenceIsNeverLongerThanThis() {
    var longest = "A".repeat(20);
    assertThat(SavedAs.of(longest, 1, 1, "a.pdf").name()).isEqualTo(longest + "-1.pdf");
    assertThatThrownBy(() -> SavedAs.of(longest + "A", 1, 1, "a.pdf"))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
