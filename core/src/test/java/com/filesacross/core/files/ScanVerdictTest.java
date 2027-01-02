package com.filesacross.core.files;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.files.ScanResults.Result;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Q-14: every combination of the words of the scanner, also of those that nobody knows yet. */
class ScanVerdictTest {

  private static final String LATER = "INVENTED_LATER";

  private static final List<String> STATUSES = List.of("COMPLETED", "SKIPPED", "FAILED", LATER, "");

  private static final List<String> RESULTS =
      List.of(
          "NO_THREATS_FOUND",
          "THREATS_FOUND",
          "UNSUPPORTED",
          "ACCESS_DENIED",
          "FAILED",
          LATER,
          "no_threats_found",
          "");

  private static final List<String> LIMITS =
      List.of(
          "OBJECT_SIZE_LIMIT_EXCEEDED",
          "EXTRACTED_FILE_LIMIT_EXCEEDED",
          "EXTRACTED_LEVEL_LIMIT_EXCEEDED",
          "EXTRACTED_BYTE_LIMIT_EXCEEDED",
          "EXTRACTION_RATIO_LIMIT_EXCEEDED");

  /** Each list that AWS has for a result, one word at a time, and more than one. */
  private static List<List<String>> reasons() {
    var reasons = new ArrayList<List<String>>();
    reasons.add(List.of());
    LIMITS.forEach(limit -> reasons.add(List.of(limit)));
    for (var other :
        List.of(
            "PASSWORD_PROTECTED",
            "UNSUPPORTED_STORAGE_CLASS",
            "UNAUTHORIZED_TO_GET_OBJECT",
            "UNAUTHORIZED_TO_ASSUME_ROLE",
            "SSE_C_ENCRYPTED_OBJECT",
            "OBJECT_E_TAG_CHANGED",
            "BUCKET_NOT_FOUND",
            LATER)) {
      reasons.add(List.of(other));
    }
    reasons.add(List.of(LATER, "PASSWORD_PROTECTED"));
    reasons.add(List.of(LATER, LIMITS.getFirst()));
    return reasons;
  }

  private static ScanVerdict verdict(String status, String result, List<String> reasons) {
    return ScanVerdict.of(new Result(UUID.randomUUID(), "tag", status, result, reasons, "receipt"));
  }

  @Test
  void onlyOneOfAllCombinationsPasses() {
    var passed = new ArrayList<String>();
    for (var status : STATUSES) {
      for (var result : RESULTS) {
        for (var reasons : reasons()) {
          var verdict = verdict(status, result, reasons);
          if (verdict == ScanVerdict.PASSED) {
            passed.add(status + " " + result + " " + reasons);
          }
          assertThat(verdict == ScanVerdict.VIRUS).isEqualTo(result.equals("THREATS_FOUND"));
          if (!result.equals("THREATS_FOUND") && !result.equals("UNSUPPORTED")) {
            assertThat(verdict.why()).isNull();
          }
        }
      }
    }
    assertThat(passed).containsExactly("COMPLETED NO_THREATS_FOUND []");
  }

  /** Whatever the status is. */
  @ParameterizedTest
  @ValueSource(strings = {"SKIPPED", "COMPLETED", "FAILED", LATER, ""})
  void whatCannotBeScannedIsRefusedForItsReason(String status) {
    for (var reasons : reasons()) {
      var why = verdict(status, "UNSUPPORTED", reasons).why();
      if (reasons.contains("PASSWORD_PROTECTED")) {
        assertThat(why).isEqualTo(RefusedWhy.PASSWORD);
      } else if (reasons.stream().anyMatch(LIMITS::contains)) {
        assertThat(why).isEqualTo(RefusedWhy.TOO_MUCH);
      } else {
        assertThat(why).isEqualTo(RefusedWhy.NOT_SCANNABLE);
      }
    }
  }
}
