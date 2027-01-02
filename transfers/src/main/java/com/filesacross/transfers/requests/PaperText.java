package com.filesacross.transfers.requests;

import com.filesacross.transfers.requests.FormText.Detail;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Every word on a form that somebody signs on paper, with the facts filled in. The page prints
 * exactly this, and the Reference, the version and the number of the page at its foot.
 *
 * @param words the version of the words
 * @param practiceDetails of the New Practice
 * @param entry the Old Practice. It isn't on the paper
 * @param oldPractice the whole paragraph that says who is asked. There is no other one
 * @param signing what somebody fills in
 */
public record PaperText(
    int words,
    String title,
    String practice,
    Detail practiceDetails,
    String intro,
    String detailsHeading,
    List<Detail> details,
    String agreeHeading,
    UUID entry,
    String oldPractice,
    String knowHeading,
    List<String> know,
    Signing signing) {

  /**
   * @param lines to write on, before the agreement
   * @param signsAs as what somebody signs for the Patient, or null when the Patient signs
   */
  public record Signing(
      String heading,
      List<String> lines,
      SignsAs signsAs,
      String agreement,
      String signature,
      String date) {}

  /**
   * @param choices to tick. Behind the last one is a line to write on
   */
  public record SignsAs(String label, List<String> choices) {}

  /** Another one for any other text, as {@link FormText#fingerprint}. */
  String fingerprint() {
    var all =
        new ArrayList<>(
            List.of(
                Integer.toString(words),
                title,
                practice,
                practiceDetails.label(),
                practiceDetails.value(),
                intro,
                detailsHeading));
    details.forEach(detail -> all.addAll(List.of(detail.label(), detail.value())));
    all.addAll(List.of(agreeHeading, entry.toString(), oldPractice, knowHeading));
    all.addAll(know);
    all.add(signing.heading());
    all.addAll(signing.lines());
    if (signing.signsAs() != null) {
      all.add(signing.signsAs().label());
      all.addAll(signing.signsAs().choices());
    }
    all.addAll(List.of(signing.agreement(), signing.signature(), signing.date()));
    return FormText.fingerprintOf(all);
  }
}
