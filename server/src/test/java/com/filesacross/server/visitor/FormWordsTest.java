package com.filesacross.server.visitor;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.details.AustralianState;
import com.filesacross.core.practices.PhoneNumber;
import com.filesacross.transfers.requests.Authority;
import com.filesacross.transfers.requests.FormFacts;
import com.filesacross.transfers.requests.FormText;
import com.filesacross.transfers.requests.FormText.Detail;
import com.filesacross.transfers.requests.FormWords;
import com.filesacross.transfers.requests.NamedPractice;
import com.filesacross.transfers.requests.PatientDetails;
import com.filesacross.transfers.requests.WhoSigns;
import com.filesacross.transfers.requests.WhoSigns.Patient;
import com.filesacross.transfers.requests.WhoSigns.SomeoneElse;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The words of the form need only the facts: no server, no database, and nothing that is stored.
 */
class FormWordsTest {

  private static final NamedPractice HARBOUR = oldPractice("Harbour Medical", "Dubbo");
  private static final NamedPractice HILL = oldPractice("Hill Rooms", "Orange");

  private static NamedPractice oldPractice(String name, String suburb) {
    return new NamedPractice(UUID.randomUUID(), name, suburb, AustralianState.NSW);
  }

  private static FormText form(String phone, List<NamedPractice> oldPractices) {
    return form(phone, oldPractices, WhoSigns.ALONE, false);
  }

  private static FormText form(
      String phone, List<NamedPractice> oldPractices, WhoSigns who, boolean isUnder18) {
    var patient =
        new PatientDetails(
            "Zoë Invented",
            LocalDate.of(1961, 4, 23),
            null,
            null,
            phone,
            who instanceof SomeoneElse);
    return new FormWords()
        .with(new FormFacts(patient, "Red Gum Clinic", phone, oldPractices, who, isUnder18));
  }

  /** So a copy for one Old Practice gives no hint at another one. */
  @Test
  void whatTheSignatureSaysNamesNoOldPractice() {
    var one = form("0491570006", List.of(HARBOUR));
    var both = form("0491570006", List.of(HARBOUR, HILL));
    assertThat(both.agreement())
        .isEqualTo(one.agreement())
        .contains("Zoë Invented", "Red Gum Clinic")
        .doesNotContain("Harbour", "Hill", "Dubbo", "Orange");
    assertThat(both.know()).isEqualTo(one.know());
    assertThat(both.oldPractices()).hasSize(2).first().isEqualTo(one.oldPractices().getFirst());
  }

  @ParameterizedTest
  @CsvSource({
    "0255501234, (02) 5550 1234",
    "0491570006, 0491 570 006",
    "1300975707, 1300 975 707",
    "1800975711, 1800 975 711",
    "131234, 13 12 34"
  })
  void aPhoneNumberIsWrittenAsPeopleKnowIt(String digits, String written) {
    assertThat(new PhoneNumber(digits).digits()).isEqualTo(digits);
    assertPhone(digits, written);
  }

  /** No such number can be saved, but if one ever is, all of it is there. */
  @ParameterizedTest
  @CsvSource({"000", "19001234", "02555012345"})
  void aNumberOfAnotherKindStaysAsItIs(String digits) {
    assertPhone(digits, digits);
  }

  private static void assertPhone(String digits, String written) {
    var form = form(digits, List.of(HARBOUR));
    assertThat(form.details()).contains(new Detail("Phone", written));
    assertThat(form.know().getLast()).endsWith("on " + written + ".");
  }

  private static final SomeoneElse MOTHER =
      new SomeoneElse("Kim Signer", null, "0491570157", Authority.PARENT, null);

  private static SomeoneElse as(Authority authority, String words) {
    return new SomeoneElse("Kim Signer", "kim@signer.example", "0491570157", authority, words);
  }

  private static List<String> allOf(FormText text) {
    var all =
        new ArrayList<>(
            List.of(
                text.intro(),
                text.detailsHeading(),
                text.agreeHeading(),
                text.knowHeading(),
                text.question(),
                text.yes(),
                text.agreement(),
                text.ownSignature()));
    all.addAll(text.know());
    text.oldPractices().forEach(one -> all.add(one.text()));
    if (text.who() != null) {
      all.addAll(List.of(text.who().heading(), text.who().text()));
    }
    return all;
  }

  /** CHILD_FACT: it stands alone, before everything else that is good to know. */
  @Test
  void whereAChildLivesIsSaidOnlyForAChild() {
    var fact =
        "Zoë Invented is under 18. Whoever is asked for the records may learn from this form where"
            + " Zoë Invented lives now.";
    for (var who : List.of(WhoSigns.ALONE, new Patient("Kim Helper"), MOTHER)) {
      var child = form("0491570006", List.of(HARBOUR), who, true);
      assertThat(child.know()).first().isEqualTo(fact);
      var adult = form("0491570006", List.of(HARBOUR), who, false);
      assertThat(allOf(adult)).noneMatch(text -> text.contains("18") || text.contains("child"));
      assertThat(adult.know()).isEqualTo(child.know().subList(1, child.know().size()));
      assertThat(adult.fingerprint()).isNotEqualTo(child.fingerprint());
    }
  }

  @Test
  void aHelperIsNamedAndThePatientSigns() {
    var form = form("0491570006", List.of(HARBOUR), new Patient("Kim Helper"), false);
    assertThat(form.who().details()).containsExactly(new Detail("Helper", "Kim Helper"));
    assertThat(form.who().text())
        .isEqualTo("Kim Helper is helping Zoë Invented with this form. Zoë Invented signs it.");
    assertThat(form.oldPractices().getFirst().text())
        .contains("and the name of whoever helps with this form")
        // What somebody typed for a name could read like a sentence of ours.
        .doesNotContain("Kim Helper");
    assertThat(form.agreement()).isEqualTo(form("0491570006", List.of(HARBOUR)).agreement());
  }

  @ParameterizedTest
  @CsvSource({
    "PARENT, , Parent, 'as a parent.', 'as a parent, and'",
    "GUARDIAN, , Guardian, 'as a guardian.', 'as a guardian, and'",
    "ATTORNEY, , 'Attorney, under a power of attorney',"
        + " 'as an attorney under a power of attorney.', 'as an attorney under a power of attorney, and'",
    "OTHER, 'Aunt who cares for her', 'Other, in their own words: Aunt who cares for her', ,"
        + " 'in the role that I described on it, and'"
  })
  void whoeverSignsForThePatientIsNamedWithTheAuthority(
      Authority authority, String words, String label, String sentence, String agreement) {
    var form = form("0491570006", List.of(HARBOUR, HILL), as(authority, words), false);
    assertThat(form.detailsHeading()).isEqualTo("The details of Zoë Invented");
    assertThat(form.who().heading()).isEqualTo("Who signs this form");
    assertThat(form.who().details())
        .containsExactly(
            new Detail("Name", "Kim Signer"),
            new Detail("Signs as", label),
            new Detail("Phone", "0491 570 157"),
            new Detail("Email", "kim@signer.example"));
    assertThat(form.who().text())
        .isEqualTo(
            "Kim Signer signs this form for Zoë Invented"
                + (sentence == null
                    ? ". The details above say as what, in the words of Kim Signer."
                    : ", " + sentence));
    // The words of whoever signs stand only on the line that says whose words they are.
    assertThat(allOf(form)).noneMatch(text -> text.contains("Aunt"));
    assertThat(form.agreement())
        .startsWith("I sign this form for Zoë Invented, ")
        .contains(agreement)
        .doesNotContain("Harbour", "Hill");
    assertThat(form.know())
        .contains("Messages about these records go to Kim Signer, and not to Zoë Invented.");
    // Each can be copied alone for its Old Practice.
    assertThat(form.oldPractices().getFirst().text())
        .contains("Kim Signer signs for Zoë Invented", "contact Kim Signer about it", "Harbour")
        .doesNotContain("Hill", "you ");
  }

  /** The Patient neither signs nor is spoken to when somebody else signs. */
  @Test
  void nothingSaysThatThePatientSignsWhenSomebodyElseDoes() {
    for (var authority : Authority.values()) {
      var words = authority == Authority.OTHER ? "Aunt" : null;
      var form = form("0491570006", List.of(HARBOUR), as(authority, words), true);
      assertThat(allOf(form))
          .noneMatch(text -> text.contains("Zoë Invented signs") || text.contains("patient"))
          .noneMatch(text -> text.contains("your records") || text.contains("contact you"));
    }
  }

  /** So nobody signs a text that names somebody else, or another authority. */
  @Test
  void everythingAboutWhoSignsIsInTheFingerprint() {
    var different =
        Stream.of(
                WhoSigns.ALONE,
                new Patient("Kim Signer"),
                new Patient("Kim Helper"),
                MOTHER,
                as(Authority.PARENT, null),
                as(Authority.GUARDIAN, null),
                as(Authority.OTHER, "Parent"),
                as(Authority.OTHER, "Aunt"))
            .map(who -> form("0491570006", List.of(HARBOUR), who, false).fingerprint());
    assertThat(different.toList()).doesNotHaveDuplicates();
  }

  /** One of the two may not be there. */
  @Test
  void nothingPromisesBothAPhoneNumberAndAnEmailAddress() {
    for (var who : List.of(WhoSigns.ALONE, new Patient("Kim Helper"), MOTHER)) {
      assertThat(form("0491570006", List.of(HARBOUR), who, false).oldPractices().getFirst().text())
          .contains("the contact details")
          .doesNotContain("phone", "email");
    }
  }

  /** NOT_LISTED: nobody knows its state, and nothing else in the form is different. */
  @Test
  void anOldPracticeThatSomebodyTypedHasNoState() {
    var typed = new NamedPractice(HARBOUR.id(), HARBOUR.name(), HARBOUR.suburb(), null);
    for (var who : List.of(WhoSigns.ALONE, new Patient("Kim Helper"), MOTHER)) {
      var listed = form("0491570006", List.of(HARBOUR), who, false);
      var asTyped = form("0491570006", List.of(typed), who, false);
      assertThat(asTyped.oldPractices().getFirst().text())
          .startsWith("Red Gum Clinic will ask Harbour Medical in Dubbo for a copy of")
          .isEqualTo(
              listed.oldPractices().getFirst().text().replace("Dubbo, NSW, for", "Dubbo for"));
      assertThat(asTyped.know()).isEqualTo(listed.know());
      assertThat(asTyped.agreement()).isEqualTo(listed.agreement());
      assertThat(asTyped.fingerprint()).isNotEqualTo(listed.fingerprint());
      assertThat(asTyped.fingerprint())
          .isEqualTo(form("0491570006", List.of(typed), who, false).fingerprint());
    }
  }

  /** What somebody typed is never taken for a place in the words. */
  @Test
  void aNameWithBracesStaysAsItIs() {
    var form = form("0491570006", List.of(HARBOUR), as(Authority.OTHER, "{name} $1"), false);
    assertThat(form.who().details())
        .contains(new Detail("Signs as", "Other, in their own words: {name} $1"));
  }
}
