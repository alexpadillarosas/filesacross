package com.filesacross.core.gate;

import static com.filesacross.core.gate.Decision.ALLOWED;
import static com.filesacross.core.gate.Decision.NOT_POSSIBLE_NOW;
import static com.filesacross.core.gate.Decision.PRACTICE_SUSPENDED;
import static com.filesacross.core.gate.Decision.PRODUCT_OFF;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.gate.Caller.Step;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * What a suspension and "Stop new requests" do with every action (AD-4). The table is written by
 * hand and has no "default", so a new action without an answer doesn't compile.
 */
class SuspendedActionsTest {

  private enum Stopped {
    /** By a suspension, and by "Stop new requests". */
    BY_BOTH,
    /** Only by a suspension. What is open can be finished without new requests. */
    BY_SUSPENSION,
    /** The own account, the Super Admin, clean-up, and what is asked again once it is found. */
    NEVER
  }

  private static Stopped stopped(Action action) {
    return switch (action) {
      case FIND_SHARED_ENTRY,
          ADD_SHARED_ENTRY,
          RECORD_SHARED_ENTRY_CALL,
          DECIDE_SHARED_ENTRY_CALL,
          CONFIRM_SHARED_ENTRY,
          PROPOSE_SHARED_ENTRY_CHANGE,
          DECIDE_SHARED_ENTRY_CHANGE,
          PREPARE_REQUEST,
          REOPEN_REQUEST,
          SEND_REQUEST,
          ASK_FOR_FILES_AFTER_COMPLETE,
          USE_PUBLIC_PAGE,
          SWITCH_PUBLIC_PAGE_ON,
          SEARCH_FROM_PUBLIC_PAGE,
          CHECK_PUBLIC_FORM,
          ASK_FOR_PAGE_CODE,
          ENTER_PAGE_CODE,
          SIGN_ON_PUBLIC_PAGE,
          SEND_PAGE_CODE ->
          Stopped.BY_BOTH;
      case SEE_OWN_PRACTICE,
          SEE_PRACTICE_DETAILS,
          CHANGE_PRACTICE_DETAILS,
          SEE_CHANGES_OF_DETAILS,
          CHANGE_REPLY_INBOX,
          CONFIRM_REPLY_INBOX,
          EMAIL_REPLY_INBOX_CODE,
          SEE_OWN_SETTINGS,
          CHANGE_OWN_SETTING,
          COUNT_OWN_OPEN_WORK,
          LIST_OWN_PEOPLE,
          SEE_CHANGES_OF_PEOPLE,
          INVITE_TO_OWN_PRACTICE,
          SEND_OWN_INVITATION_AGAIN,
          CANCEL_OWN_INVITATION,
          CHANGE_ROLE,
          REMOVE_PERSON,
          RESET_STAFF,
          SEE_REQUEST,
          SEE_WHO_OPENED_REQUEST,
          CHANGE_REQUEST,
          CHECK_PRIVATE_PERSON,
          CHECK_SIGNER,
          SHOW_SIGNING_CODE,
          GO_ON_SIGNING,
          SEE_WHAT_IS_SIGNED,
          RETURN_UNSIGNED,
          SIGN,
          OPEN_LINK,
          GO_ON_WITH_LINK,
          SEE_WHAT_WAS_SENT,
          DOWNLOAD_WHAT_WAS_SIGNED,
          ANSWER_REQUEST,
          CHOOSE_REMINDER,
          SEE_UPLOADS,
          UPLOAD_FILE,
          REMOVE_UPLOAD,
          LEAVE_OUT_UPLOAD,
          TAKE_BACK_UPLOADS,
          CONFIRM_FILE,
          SEND_RECORDS,
          EMAIL_LINK_CODE,
          UNLOCK_LINK,
          WITHDRAW_REQUEST,
          CLOSE_REQUEST,
          SEND_REQUEST_AGAIN,
          SEE_SHARED_ENTRY,
          CONFIRM_ADDRESS_AGAIN,
          DECIDE_ADDRESS_AGAIN,
          TAKE_ADDRESS_AGAIN,
          RESUME_REQUEST,
          PAUSE_REMINDERS,
          EXTEND_LINK,
          ADD_NOTE,
          DELETE_NOTE,
          UNDO_SENDING,
          TAKE_BACK_SHARED_ENTRY_CHANGE,
          EMAIL_REQUEST,
          EMAIL_REQUEST_ENDED,
          EMAIL_REQUEST_REMINDER,
          REMIND_OLD_PRACTICES,
          EMAIL_ABOUT_UPLOADS,
          EMAIL_REQUEST_ENDS_SOON,
          EMAIL_LINK_ENDS_SOON,
          EMAIL_REQUEST_ANSWERED,
          END_OVERDUE_REQUESTS,
          EMAIL_FORM,
          EMAIL_FORM_TO_SIGN,
          SEE_OWN_PUBLIC_PAGE,
          SWITCH_PUBLIC_PAGE_OFF,
          RELEASE_RECORDS,
          EMAIL_SENDING_RECEIPT,
          DOWNLOAD_RECORD,
          EMAIL_RECORD_ARRIVED,
          SEND_PAGE_FORM_SIGNED,
          CONFIRM_FILES,
          END_UNCONFIRMED_RECORDS,
          EMAIL_ABOUT_RECORDS,
          CHOOSE_CALL_AGAIN,
          END_CALL_TO_PERSON,
          PRINT_FORM,
          ATTACH_PAPER_FORM,
          EMAIL_PRIVATE_PERSON,
          RECORD_ARRIVED_ANOTHER_WAY,
          EMAIL_REQUEST_ARRIVED ->
          Stopped.BY_SUSPENSION;
      case SEE_SYSTEM_STATUS,
          SET_UP_OWN_ACCOUNT,
          SIGN_IN,
          SEE_WHETHER_REMEMBERED,
          SEE_OWN_SESSION,
          SIGN_OUT,
          CONNECT_NEW_APP,
          MAKE_FIRST_RECOVERY_CODES,
          MAKE_NEW_RECOVERY_CODES,
          CONFIRM_RECOVERY_CODES,
          FORGET_COMPUTERS,
          CHANGE_OWN_PASSWORD,
          CHOOSE_OWN_MODE,
          CHOOSE_OWN_PALETTE,
          LIST_PRACTICES,
          CREATE_PRACTICE,
          LIST_PEOPLE_OF_PRACTICE,
          SEE_PRACTICE_CHECKS,
          RECORD_PRACTICE_CHECK,
          SEE_PRACTICE_STOPS,
          SEE_ARRIVALS_OF_PRACTICE,
          SUSPEND_PRACTICE,
          END_SUSPENSION,
          STOP_NEW_REQUESTS,
          ALLOW_NEW_REQUESTS,
          INVITE_PRACTICE_ADMIN,
          SEND_INVITATION_AGAIN,
          CANCEL_INVITATION,
          SEE_RESET_OF_PRACTICE_ADMIN,
          RECORD_RESET_CALL,
          RESET_PRACTICE_ADMIN,
          SEE_SETTINGS,
          CHANGE_SETTING,
          HELP_PRACTICE,
          GO_ON_HELPING,
          STOP_HELPING,
          SEE_HELP_HISTORY,
          SEE_EMAIL_WORDS,
          CHANGE_EMAIL_WORDS,
          DECIDE_SHARED_ENTRY_CALL_OF_PRACTICE,
          SEE_SHARED_ENTRY_CALLS,
          DECIDE_SHARED_ENTRY_CHANGE_OF_PRACTICE,
          REVERSE_SHARED_ENTRY_CHANGE,
          SEE_SHARED_ENTRY_CHANGES,
          SEE_WAITING_ENTRIES,
          DECIDE_WAITING_ENTRY,
          EMAIL_CHANGE_REMINDER,
          EMAIL_ADDRESS_REPLACED,
          END_OVERDUE_CHANGES,
          NOTE_ADDRESS_CHANGES,
          MOVE_REQUESTS_OF_ENTRY,
          USE_SIGNING_CODE,
          LEAVE_SIGNING,
          SEE_WHETHER_SIGNED,
          USE_LINK,
          USE_REFERENCE,
          LEAVE_LINK,
          SEE_WHETHER_ANSWERED,
          EMAIL_INVITATION,
          EMAIL_PRACTICE_CHANGED,
          EMAIL_PRACTICE_STILL_SUSPENDED,
          EMAIL_FILE_CHANGED,
          EMAIL_SCANS_LATE,
          EMAIL_ABOUT_SIGN_IN,
          REMOVE_EXPIRED_SIGN_INS,
          REMOVE_UNFINISHED_FILES,
          REMOVE_UNSENT_UPLOADS,
          CLEAR_PAST_DAYS,
          CHECK_UPLOADS,
          LOCK_SENT_FILES,
          DELETE_UNSIGNED_REQUESTS,
          CREATE_SUPER_ADMIN,
          RESET_SUPER_ADMIN,
          SEE_OWN_PASSKEYS,
          CHANGE_OWN_PASSKEYS,
          OPEN_EMAILED_FORM,
          OPEN_PUBLIC_PAGE,
          SEE_PUBLIC_PAGE_OF_PRACTICE,
          ADD_PUBLIC_PAGE_ADDRESS,
          REMOVE_RELEASED_ORIGINALS,
          SEE_RELEASE,
          ANSWER_INVITATION ->
          Stopped.NEVER;
    };
  }

  private static final Gate GATE = new Gate();

  private static PracticeState practice(boolean suspended, boolean switchedOn) {
    return new PracticeState(
        UUID.randomUUID(),
        suspended,
        Set.of(PracticeCheck.values()),
        true,
        switchedOn ? Set.of(Product.TRANSFERS) : Set.of());
  }

  /** Everybody but whoever helps, who sees no Request, and changes a suspended practice too. */
  private static List<Caller> callersOf(PracticeState practice) {
    var id = UUID.randomUUID();
    return Stream.of(
            Stream.of(
                new Caller.Visitor(),
                new Caller.ServerCommand(),
                new Caller.Worker(practice),
                new Caller.Person(id, Role.SUPER_ADMIN, null),
                new Caller.Person(id, Role.PRACTICE_ADMIN, practice),
                new Caller.Person(id, Role.STAFF, practice),
                new Caller.PageVisitor(id, practice),
                new Caller.PageVisitor(id, practice, true),
                new Caller.Unfinished(id, Role.STAFF, Step.NEW_APP),
                new Caller.Unfinished(id, Role.STAFF, Step.SAVE_CODES)),
            Stream.of(GrantPurpose.values())
                .flatMap(purpose ->
                    Stream.of(true, false)
                        .map(isConfirmed ->
                            new Caller.GrantHolder(id, purpose, practice, isConfirmed))))
        .flatMap(one -> one)
        .map(Caller.class::cast)
        .toList();
  }

  @ParameterizedTest
  @EnumSource(Action.class)
  void everyActionStopsOrGoesOn(Action action) {
    var stopped = stopped(action);
    var suspended = stopped == Stopped.NEVER ? ALLOWED : PRACTICE_SUSPENDED;
    var switchedOff =
        stopped != Stopped.BY_BOTH
            ? ALLOWED
            // Who has a public page open never learns why it stopped.
            : action.who() == Action.Who.PAGE_VISITOR
                    || action.who() == Action.Who.CONFIRMED_PAGE_VISITOR
                ? NOT_POSSIBLE_NOW
                : PRODUCT_OFF;
    var usual = callersOf(practice(false, true));
    var asked = 0;
    for (var index = 0; index < usual.size(); index++) {
      if (GATE.decide(usual.get(index), action) != ALLOWED) {
        continue;
      }
      asked++;
      // A visitor who hasn't confirmed anything learns only that it isn't possible.
      var said =
          suspended != ALLOWED
                  && (usual.get(index) instanceof Caller.PageVisitor
                      || usual.get(index) instanceof Caller.GrantHolder holder
                          && !holder.isConfirmed())
              ? NOT_POSSIBLE_NOW
              : suspended;
      assertThat(GATE.decide(callersOf(practice(true, true)).get(index), action)).isEqualTo(said);
      assertThat(GATE.decide(callersOf(practice(false, false)).get(index), action))
          .isEqualTo(switchedOff);
      // BOTH: the suspension counts, whatever the other one says.
      assertThat(GATE.decide(callersOf(practice(true, false)).get(index), action)).isEqualTo(said);
    }
    // Two are only for whoever helps a practice.
    assertThat(asked > 0)
        .isEqualTo(action != Action.GO_ON_HELPING && action != Action.STOP_HELPING);
  }

  /** The Super Admin may do these, and neither whoever helps nor anybody of the practice. */
  @Test
  void onlyTheSuperAdminStopsAPracticeOrLetsItGoOn() {
    var id = UUID.randomUUID();
    for (var practice :
        List.of(practice(true, true), practice(true, false), practice(false, true))) {
      for (var action :
          List.of(
              Action.SUSPEND_PRACTICE,
              Action.END_SUSPENSION,
              Action.STOP_NEW_REQUESTS,
              Action.ALLOW_NEW_REQUESTS,
              Action.SEE_PRACTICE_STOPS,
              Action.SEE_ARRIVALS_OF_PRACTICE)) {
        assertThat(
                callersOf(practice).stream()
                    .filter(caller -> GATE.decide(caller, action) == ALLOWED)
                    .toList())
            .singleElement()
            .matches(caller ->
                caller instanceof Caller.Person person && person.role() == Role.SUPER_ADMIN);
        assertThat(GATE.decide(new Caller.Helper(id, id, practice), action)).isNotEqualTo(ALLOWED);
      }
    }
  }
}
