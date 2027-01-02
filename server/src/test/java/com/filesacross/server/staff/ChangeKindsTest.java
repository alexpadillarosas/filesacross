package com.filesacross.server.staff;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.details.PracticeDetails;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.history.PracticeChange.What;
import com.filesacross.core.people.Team;
import com.filesacross.server.database.OpenHistory;
import com.filesacross.server.staff.ChangesAnswer.ChangeKind;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** What a practice sees of its own History, and what it doesn't see for a reason. */
class ChangeKindsTest {

  /** Each event that neither list shows, with why. */
  private static final Map<String, List<String>> NOT_SHOWN =
      Map.of(
          "each setting shows its own changes",
          List.of("SETTING_CHANGED"),
          "nothing was changed, only tried",
          List.of("CODE_REFUSED", "INVITATION_REFUSED", "PUBLIC_PAGE_ADDRESS_REFUSED"),
          "it follows a change of a setting, which is shown",
          List.of("SETTING_APPLIED"),
          "only FilesAcross checks practices and creates them",
          List.of("PRACTICE_CREATED", "PRACTICE_CHECK_RECORDED", "PRACTICE_CHECKED"),
          "only FilesAcross sees them",
          List.of(
              "PRACTICE_HELP_STARTED",
              "PRACTICE_HELP_LEFT",
              "PRACTICE_HELP_ENDED",
              "PRACTICE_PAGE_SEEN",
              "EMAIL_WORDS_CHANGED",
              "PRACTICE_SUSPENDED",
              "PRACTICE_SUSPENSION_ENDED",
              "NEW_REQUESTS_STOPPED",
              "NEW_REQUESTS_ALLOWED",
              "ADDRESS_BLOCKED"),
          "it is about how one person signs in, and nobody else changed it",
          List.of(
              "ACCOUNT_CREATED",
              "SET_UP_LINK_MADE",
              "SET_UP_FINISHED",
              "PASSWORD_CHANGED",
              "SIGNED_IN",
              "SIGN_IN_REFUSED",
              "SIGN_IN_LOCKED",
              "SIGNED_OUT",
              "SESSION_ENDED",
              "RECOVERY_CODES_MADE",
              "RECOVERY_CODES_SAVED",
              "RECOVERY_CODE_USED",
              "AUTHENTICATOR_CONNECTED",
              "CONFIRMATION_REFUSED",
              "COMPUTER_REMEMBERED",
              "COMPUTER_FORGOTTEN",
              "ALL_COMPUTERS_FORGOTTEN",
              "PASSKEY_ADDED",
              "PASSKEY_FIRST_USED",
              "PASSKEYS_COMPLETE",
              "PASSKEY_REMOVED"),
          "it is about the shared list of old practices, not about this one",
          List.of(
              "SHARED_ENTRY_ADDED",
              "SHARED_ENTRY_CALLED",
              "SHARED_ENTRY_CONFIRMED",
              "SHARED_ENTRY_NOT_LISTED",
              "SHARED_ENTRY_CALL_OVERTAKEN",
              "SHARED_ENTRY_CHANGE_PROPOSED",
              "SHARED_ENTRY_CHANGE_SECONDED",
              "SHARED_ENTRY_CHANGE_APPROVED",
              "SHARED_ENTRY_CHANGE_REJECTED",
              "SHARED_ENTRY_CHANGE_TAKEN_BACK",
              "SHARED_ENTRY_CHANGE_TIMED_OUT",
              "SHARED_ENTRY_CHANGE_CANCELLED",
              "SHARED_ENTRY_CHANGE_REVERSED",
              "SHARED_ENTRY_APPROVED",
              "SHARED_ENTRY_MERGED",
              "SHARED_ENTRY_REJECTED"),
          "the page of the Request shows it",
          List.of(
              "REQUEST_DEADLINE_CHANGED",
              "SIGNING_PACK_PREPARED",
              "SIGNING_PACK_CHANGED",
              "REQUEST_STATUS_CHANGED",
              "SIGNING_CODE_SHOWN",
              "SIGNING_OPENED",
              "SIGNING_RETURNED",
              "SIGNING_ENDED",
              "SIGNING_FINISHED",
              "REQUEST_DELETED",
              "SIGNED_FORM_OPENED",
              "SIGNED_FORM_CHANGED",
              "SIGNER_CHECKED",
              "SIGNER_CHECK_CORRECTED",
              "PRIVATE_PERSON_CHECKED",
              "PRIVATE_PERSON_CHECK_CHANGED",
              "PRIVATE_PERSON_CHECK_WITHDRAWN",
              "PRIVATE_PERSON_CHECK_ENDED",
              "PRIVATE_PERSON_NOT_BELIEVED",
              "SENDING_STARTED",
              "SENDING_UNDONE",
              "SENDING_STOPPED",
              "SENT_EMAIL_CAME_BACK",
              "SENT_EMAIL_MARKED_AS_SPAM",
              "SENT_EMAIL_NEVER_LEFT",
              "ENDED_EMAIL_NOT_DELIVERED",
              "ADDRESS_ON_HOLD",
              "ADDRESS_HOLD_ENDED",
              "ADDRESS_REPLACED",
              "RECIPIENT_MERGED",
              "LINK_OPENED",
              "BROWSER_REMEMBERED",
              "LINK_OPENED_WITHOUT_CODE",
              "LINK_WRONG_CODES",
              "LINK_LOCKED",
              "LINK_UNLOCKED",
              "LINK_CODE_NEVER_LEFT",
              "LINK_CODE_CAME_BACK",
              "LINK_CODE_MARKED_AS_SPAM",
              "SIGNED_FORM_COPY_SAVED",
              "SIGNED_FORM_NOT_READABLE",
              "NOTE_DELETED",
              "RECORDS_SENT",
              "UNSENT_FILES_DELETED",
              "REMINDER_MADE",
              "REMINDER_NEVER_LEFT",
              "REMINDERS_RAN_OUT",
              "REMINDER_UNCLEAR",
              "ANSWER_TIME_OVER",
              "FILES_REFUSED",
              "FILES_LEFT_OUT",
              "FILES_TAKEN_BACK",
              "FILES_RETURNED",
              "CHECK_DELAYED",
              "REMINDERS_PAUSED",
              "PAUSE_ENDED",
              "REMINDER_CHOSEN",
              "LINK_EXTENDED",
              "SIGNING_LINK_EMAILED",
              "SIGNING_LINK_RETURNED",
              "FILES_CONFIRMED",
              "FILE_NOT_THEIRS",
              "SENT_FILE_REMOVED",
              "LINK_END_WARNED",
              "FILES_RECEIVED",
              "RECEIPT_NOT_DELIVERED",
              "FILE_DOWNLOADED",
              "ARRIVAL_EMAIL_NOT_DELIVERED",
              "RECEIVED_FILES_CONFIRMED",
              "UNCONFIRMED_FILES_DELETED",
              "DELETION_WARNING_NOT_DELIVERED",
              "CALL_AGAIN_CHOSEN",
              "PERSON_TOLD",
              "MORE_FILES_ASKED",
              "FORM_PRINTED",
              "PAPER_FORM_ATTACHED",
              "PAPER_FORM_OPENED",
              "PAPER_FORM_CONFIRMED",
              "PERSON_EMAILED",
              "PERSON_NOT_EMAILED",
              "FILE_ANSWERED",
              "BLOCKED_FILES_DELETED",
              "BLOCKED_EMAIL_NOT_DELIVERED"));

  private static Set<HistoryEvent> shown() {
    var shown = new HashSet<>(PracticeDetails.CHANGES);
    shown.addAll(Team.CHANGES);
    return shown;
  }

  @Test
  void eachEventIsInOneListOrHasAReason() {
    assertThat(PracticeDetails.CHANGES).doesNotContainAnyElementsOf(Team.CHANGES);
    var all = new ArrayList<>(shown().stream().map(Enum::name).toList());
    NOT_SHOWN.values().forEach(all::addAll);
    assertThat(all)
        .as("Show a new event in PracticeDetails or Team, or say here why it isn't shown")
        .containsExactlyInAnyOrderElementsOf(
            Arrays.stream(HistoryEvent.values()).map(Enum::name).toList());
  }

  @Test
  void theListsAreWhatThePagesCanSay() {
    assertThat(Arrays.stream(ChangeKind.values()).map(Enum::name))
        .containsExactlyInAnyOrderElementsOf(shown().stream().map(Enum::name).toList());
  }

  /** Whoever acts in the practice sees the same lists as its Practice Admin. */
  @Test
  void theDatabaseShowsAllOfThemWhileHelping() {
    assertThat(OpenHistory.whileHelping())
        .containsAll(shown().stream().map(Enum::name).toList())
        .contains("SETTING_CHANGED")
        .doesNotContain("SETTING_APPLIED");
  }

  @Test
  void eachDetailOfAPracticeHasWords() {
    assertThat(Arrays.stream(What.values()).map(Enum::name))
        .containsAll(Arrays.stream(Detail.OfPractice.values()).map(Enum::name).toList())
        .containsAll(Arrays.stream(Detail.OfInvitation.values()).map(Enum::name).toList());
  }
}
