package com.filesacross.server.visitor;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.details.AustralianState;
import com.filesacross.core.practices.PhoneNumber;
import com.filesacross.transfers.directory.DirectoryEntry;
import com.filesacross.transfers.requests.FormFacts;
import com.filesacross.transfers.requests.FormText;
import com.filesacross.transfers.requests.FormText.Detail;
import com.filesacross.transfers.requests.FormWords;
import com.filesacross.transfers.requests.PatientDetails;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The words of the form need only the facts: no server, no database, and nothing that is stored.
 */
class FormWordsTest {

  private static final DirectoryEntry HARBOUR = oldPractice("Harbour Medical", "Dubbo");
  private static final DirectoryEntry HILL = oldPractice("Hill Rooms", "Orange");

  private static DirectoryEntry oldPractice(String name, String suburb) {
    return new DirectoryEntry(
        UUID.randomUUID(),
        name,
        suburb,
        AustralianState.NSW,
        "0255501234",
        "https://listing.example/invented");
  }

  private static FormText form(String phone, List<DirectoryEntry> oldPractices) {
    var patient =
        new PatientDetails("Zoë Invented", LocalDate.of(1961, 4, 23), null, null, phone, false);
    return new FormWords().with(new FormFacts(patient, "Red Gum Clinic", phone, oldPractices));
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
}
