package com.filesacross.transfers.requests;

import com.filesacross.transfers.requests.FormText.Detail;
import com.filesacross.transfers.requests.PaperText.Signing;
import com.filesacross.transfers.requests.PaperText.SignsAs;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The only place that has the words of the form on paper, and puts the facts in them. They are
 * those of {@link FormWords}, but for what somebody writes on it by hand.
 */
public final class PaperWords {

  /** The newest one, which is printed now. */
  public static final int VERSION = 1;

  private static final Words WORDS = Words.read("paper-words-" + VERSION);

  private PaperWords() {}

  /**
   * @param oldPractice of the Directory. Nobody prints a form with words that somebody typed on a
   *     public page, because such a form is signed already
   * @param isUnder18 whether the Patient is, on the day of the signature
   */
  static PaperText with(
      PatientDetails patient,
      String practice,
      String phone,
      NamedPractice oldPractice,
      boolean isUnder18) {
    var signs = patient.someoneElseSigns() ? SignedBy.SOMEONE_ELSE : SignedBy.PATIENT;
    var born = FormWords.date(patient.dateOfBirth());
    var facts = new HashMap<String, String>();
    facts.put("name", patient.name());
    facts.put("born", born);
    facts.put("practice", practice);
    facts.put("practicePhone", FormWords.grouped(phone));
    facts.put("oldPractice", oldPractice.name());
    facts.put("suburb", oldPractice.suburb());
    facts.put("state", oldPractice.state().name());
    var details = new ArrayList<Detail>();
    add(details, facts, "name", patient.name());
    add(details, facts, "previousName", patient.previousName());
    add(details, facts, "dateOfBirth", born);
    add(
        details,
        facts,
        "phone",
        patient.phone() == null ? null : FormWords.grouped(patient.phone()));
    add(details, facts, "email", patient.email());
    var isSomeoneElse = patient.someoneElseSigns();
    var know = new ArrayList<String>();
    if (isUnder18) {
      know.add(fill(facts, "child"));
    }
    if (isSomeoneElse) {
      know.add(fill(facts, "messages"));
    }
    for (var word : List.of("filesAcross", "money", "withdraw")) {
      know.add(fill(facts, word));
    }
    return new PaperText(
        VERSION,
        fill(facts, "title"),
        practice,
        new Detail(fill(facts, "practicePhone"), FormWords.grouped(phone)),
        fill(facts, "intro"),
        fill(facts, isSomeoneElse ? "detailsHeading.someoneElse" : "detailsHeading"),
        List.copyOf(details),
        fill(facts, "agreeHeading"),
        oldPractice.id(),
        fill(facts, "oldPractice." + signs),
        fill(facts, "knowHeading"),
        List.copyOf(know),
        new Signing(
            fill(facts, "signHeading." + signs),
            (isSomeoneElse ? List.of("signerName", "signerContact") : List.of("helper"))
                .stream().map(line -> fill(facts, line)).toList(),
            isSomeoneElse
                ? new SignsAs(
                    fill(facts, "signsAs"),
                    Stream.of(Authority.values())
                        .map(one -> fill(facts, "signsAs." + one))
                        .toList())
                : null,
            fill(facts, "agreement." + signs),
            fill(facts, "signature"),
            fill(facts, "date")));
  }

  private static String fill(Map<String, String> facts, String word) {
    return WORDS.fill(word, facts);
  }

  private static void add(
      List<Detail> details, Map<String, String> facts, String label, String value) {
    if (value != null) {
      details.add(new Detail(fill(facts, label), value));
    }
  }
}
