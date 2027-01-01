package com.filesacross.server.aws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.ScanResults.Result;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The words between the server and infra/server/bin/scan-one. */
class ScanHelperTest {

  private static final UUID FILE = UUID.fromString("0190c1a0-0000-4000-8000-0000000000f1");

  private final List<String> asked = new ArrayList<>();

  private ScanHelper says(String answer) {
    return new ScanHelper(question -> {
      asked.add(question);
      return question.equals("next") ? answer : "ok\n";
    });
  }

  @Test
  void eachLineIsOneResult() {
    var helper =
        says(
            FILE
                + " abc-2 COMPLETED NO_THREATS_FOUND - r+/=\n"
                + "unknown two\n"
                + FILE
                + " abc-2 SKIPPED UNSUPPORTED PASSWORD_PROTECTED,INVENTED_LATER three\nok\n");
    var first = new Result(FILE, "abc-2", "COMPLETED", "NO_THREATS_FOUND", List.of(), "r+/=");
    assertThat(helper.next())
        .containsExactly(
            first,
            new Result(
                FILE,
                "abc-2",
                "SKIPPED",
                "UNSUPPORTED",
                List.of("PASSWORD_PROTECTED", "INVENTED_LATER"),
                "three"));
    // It is about none of our files, so it goes at once.
    assertThat(asked).containsExactly("next", "done two");
    helper.remove(first);
    helper.scanAgain(FILE);
    assertThat(asked).endsWith("done r+/=", "scan " + FILE);
    assertThat(first.toString()).doesNotContain("0190c1a0", "abc-2");
  }

  /** It stays in the queue, until that puts it aside. The others are read. */
  @Test
  void oneOfOurFilesInAnUnknownFormIsNotRemoved() {
    var helper =
        says(
            "unusable word one\nunusable too-many-reasons two\n"
                + FILE
                + " abc-2 COMPLETED NO_THREATS_FOUND - three\nok\n");
    assertThat(helper.next()).extracting(Result::receipt).containsExactly("three");
    assertThat(asked).containsExactly("next");
  }

  @Test
  void anEmptyQueueGivesNothing() {
    assertThat(says("ok\n").next()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "failed\n",
        "ok",
        "nonsense\nok\n",
        "unknown two\n",
        "unusable Invented one\nok\n",
        "a b c d e f\nok\n"
      })
  void anotherAnswerIsNone(String answer) {
    assertThatThrownBy(() -> says(answer).next())
        .isInstanceOf(TemporarilyUnavailableException.class);
  }

  @Test
  void aRefusalIsNeverTakenForDone() {
    var helper = new ScanHelper(_ -> "failed\n");
    assertThatThrownBy(() -> helper.scanAgain(FILE))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }
}
