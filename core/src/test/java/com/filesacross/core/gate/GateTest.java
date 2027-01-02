package com.filesacross.core.gate;

import static com.filesacross.core.gate.Decision.ALLOWED;
import static com.filesacross.core.gate.Decision.HELP_ENDED;
import static com.filesacross.core.gate.Decision.NOT_ALLOWED;
import static com.filesacross.core.gate.Decision.NOT_SIGNED_IN;
import static com.filesacross.core.gate.Decision.PRACTICE_NOT_CHECKED;
import static com.filesacross.core.gate.Decision.PRACTICE_SUSPENDED;
import static com.filesacross.core.gate.Decision.PRODUCT_OFF;
import static com.filesacross.core.gate.PracticeCheck.ABN;
import static com.filesacross.core.gate.PracticeCheck.CALL;
import static com.filesacross.core.gate.PracticeCheck.LISTING;
import static com.filesacross.core.gate.Product.TRANSFERS;
import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.gate.Action.Who;
import com.filesacross.core.gate.Caller.Step;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Every action, tried by every kind of caller. The answers are written by hand. */
class GateTest {

  private static final Set<PracticeCheck> ALL_CHECKS = Set.of(PracticeCheck.values());

  /**
   * In this order: a visitor, two unfinished sign-ins, the Super Admin, the private command, a
   * Practice Admin, Staff, the worker, a visitor with a form before and after the right answer, the
   * Super Admin who acts in a practice, and one whose entry for that doesn't count. The practice is
   * checked.
   */
  private static final List<Caller> CALLERS =
      List.of(
          new Caller.Visitor(),
          new Caller.Unfinished(UUID.randomUUID(), Role.SUPER_ADMIN, Step.NEW_APP),
          new Caller.Unfinished(UUID.randomUUID(), Role.SUPER_ADMIN, Step.SAVE_CODES),
          new Caller.Person(UUID.randomUUID(), Role.SUPER_ADMIN, null),
          new Caller.ServerCommand(),
          new Caller.Person(UUID.randomUUID(), Role.PRACTICE_ADMIN, practice(false, TRANSFERS)),
          new Caller.Person(UUID.randomUUID(), Role.STAFF, practice(false, TRANSFERS)),
          new Caller.Worker(practice(false, TRANSFERS)),
          signer(practice(false, TRANSFERS), false),
          signer(practice(false, TRANSFERS), true),
          helperOf(practice(false, TRANSFERS)),
          new Caller.FormerHelper(new Caller.Person(UUID.randomUUID(), Role.SUPER_ADMIN, null)));

  private static final List<Decision> ANYONE =
      List.of(
          ALLOWED,
          ALLOWED,
          ALLOWED,
          ALLOWED,
          NOT_ALLOWED,
          ALLOWED,
          ALLOWED,
          NOT_ALLOWED,
          ALLOWED,
          ALLOWED,
          ALLOWED,
          ALLOWED);
  private static final List<Decision> ANY_SESSION =
      List.of(
          NOT_SIGNED_IN,
          ALLOWED,
          ALLOWED,
          ALLOWED,
          NOT_ALLOWED,
          ALLOWED,
          ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          ALLOWED,
          ALLOWED);
  private static final List<Decision> SUPER_ADMIN =
      List.of(
          NOT_SIGNED_IN,
          NOT_ALLOWED,
          NOT_ALLOWED,
          ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          HELP_ENDED);
  private static final List<Decision> COMMAND =
      List.of(
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED);
  private static final List<Decision> SIGNED_IN =
      List.of(
          NOT_SIGNED_IN,
          NOT_ALLOWED,
          NOT_ALLOWED,
          ALLOWED,
          NOT_ALLOWED,
          ALLOWED,
          ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          HELP_ENDED);
  private static final List<Decision> PERSON_OF_PRACTICE =
      List.of(
          NOT_SIGNED_IN,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          ALLOWED,
          ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          HELP_ENDED);
  private static final List<Decision> PRACTICE_ADMIN =
      List.of(
          NOT_SIGNED_IN,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          HELP_ENDED);
  private static final List<Decision> WORKER =
      List.of(
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED);

  private static final List<Decision> SIGNER =
      List.of(
          NOT_SIGNED_IN,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          ALLOWED,
          ALLOWED,
          NOT_ALLOWED,
          HELP_ENDED);
  private static final List<Decision> CONFIRMED_SIGNER =
      List.of(
          NOT_SIGNED_IN,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          ALLOWED,
          NOT_ALLOWED,
          HELP_ENDED);

  private static final List<Decision> PRACTICE_ADMIN_OR_SUPPORT = withHelper(PRACTICE_ADMIN);
  private static final List<Decision> SUPER_ADMIN_OR_SUPPORT = withHelper(SUPER_ADMIN);
  private static final List<Decision> SUPPORT =
      List.of(
          NOT_SIGNED_IN,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          ALLOWED,
          HELP_ENDED);

  /** The same, and also for the Super Admin who acts in the practice. */
  private static List<Decision> withHelper(List<Decision> decisions) {
    var changed = new ArrayList<>(decisions);
    assertThat(changed.set(10, ALLOWED)).isEqualTo(NOT_ALLOWED);
    return changed;
  }

  /** None of these has a link. */
  private static final List<Decision> LINK_HOLDER =
      List.of(
          NOT_SIGNED_IN,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          NOT_ALLOWED,
          HELP_ENDED);

  private static final Map<Action, List<Decision>> EXPECTED =
      Map.ofEntries(
          entry(Action.SEE_SYSTEM_STATUS, ANYONE),
          entry(Action.SET_UP_OWN_ACCOUNT, ANYONE),
          entry(Action.SIGN_IN, ANYONE),
          entry(Action.SEE_WHETHER_REMEMBERED, ANYONE),
          entry(Action.SEE_OWN_SESSION, ANY_SESSION),
          entry(Action.SIGN_OUT, ANY_SESSION),
          entry(
              Action.CONNECT_NEW_APP,
              List.of(
                  NOT_SIGNED_IN,
                  ALLOWED,
                  NOT_ALLOWED,
                  NOT_ALLOWED,
                  NOT_ALLOWED,
                  NOT_ALLOWED,
                  NOT_ALLOWED,
                  NOT_ALLOWED,
                  NOT_ALLOWED,
                  NOT_ALLOWED,
                  NOT_ALLOWED,
                  HELP_ENDED)),
          entry(
              Action.MAKE_FIRST_RECOVERY_CODES,
              List.of(
                  NOT_SIGNED_IN,
                  NOT_ALLOWED,
                  ALLOWED,
                  NOT_ALLOWED,
                  NOT_ALLOWED,
                  NOT_ALLOWED,
                  NOT_ALLOWED,
                  NOT_ALLOWED,
                  NOT_ALLOWED,
                  NOT_ALLOWED,
                  NOT_ALLOWED,
                  HELP_ENDED)),
          entry(
              Action.CONFIRM_RECOVERY_CODES,
              List.of(
                  NOT_SIGNED_IN,
                  NOT_ALLOWED,
                  ALLOWED,
                  ALLOWED,
                  NOT_ALLOWED,
                  ALLOWED,
                  ALLOWED,
                  NOT_ALLOWED,
                  NOT_ALLOWED,
                  NOT_ALLOWED,
                  NOT_ALLOWED,
                  HELP_ENDED)),
          entry(Action.MAKE_NEW_RECOVERY_CODES, SIGNED_IN),
          entry(Action.FORGET_COMPUTERS, SIGNED_IN),
          entry(Action.CHANGE_OWN_PASSWORD, SIGNED_IN),
          entry(Action.CHOOSE_OWN_MODE, SIGNED_IN),
          entry(Action.CHOOSE_OWN_PALETTE, SIGNED_IN),
          entry(Action.LIST_PRACTICES, SUPER_ADMIN),
          entry(Action.CREATE_PRACTICE, SUPER_ADMIN),
          entry(Action.LIST_PEOPLE_OF_PRACTICE, SUPER_ADMIN),
          entry(Action.SEE_PRACTICE_CHECKS, SUPER_ADMIN),
          entry(Action.RECORD_PRACTICE_CHECK, SUPER_ADMIN),
          entry(Action.SEE_PRACTICE_STOPS, SUPER_ADMIN),
          entry(Action.SUSPEND_PRACTICE, SUPER_ADMIN),
          entry(Action.END_SUSPENSION, SUPER_ADMIN),
          entry(Action.STOP_NEW_REQUESTS, SUPER_ADMIN),
          entry(Action.ALLOW_NEW_REQUESTS, SUPER_ADMIN),
          entry(Action.INVITE_PRACTICE_ADMIN, SUPER_ADMIN),
          entry(Action.SEND_INVITATION_AGAIN, SUPER_ADMIN),
          entry(Action.CANCEL_INVITATION, SUPER_ADMIN),
          entry(Action.SEE_RESET_OF_PRACTICE_ADMIN, SUPER_ADMIN_OR_SUPPORT),
          entry(Action.RECORD_RESET_CALL, SUPER_ADMIN_OR_SUPPORT),
          entry(Action.RESET_PRACTICE_ADMIN, SUPER_ADMIN_OR_SUPPORT),
          entry(Action.SEE_SETTINGS, SUPER_ADMIN),
          entry(Action.CHANGE_SETTING, SUPER_ADMIN),
          entry(Action.SEE_OWN_SETTINGS, PRACTICE_ADMIN_OR_SUPPORT),
          entry(Action.CHANGE_OWN_SETTING, PRACTICE_ADMIN_OR_SUPPORT),
          entry(Action.COUNT_OWN_OPEN_WORK, PRACTICE_ADMIN),
          entry(Action.SEE_CHANGES_OF_DETAILS, PRACTICE_ADMIN_OR_SUPPORT),
          entry(Action.SEE_CHANGES_OF_PEOPLE, PRACTICE_ADMIN_OR_SUPPORT),
          entry(Action.HELP_PRACTICE, SUPER_ADMIN),
          entry(Action.SEE_HELP_HISTORY, SUPER_ADMIN),
          entry(Action.GO_ON_HELPING, SUPPORT),
          entry(Action.STOP_HELPING, SUPPORT),
          entry(Action.SEE_EMAIL_WORDS, SUPER_ADMIN),
          entry(Action.CHANGE_EMAIL_WORDS, SUPER_ADMIN),
          entry(Action.SEE_OWN_PRACTICE, PERSON_OF_PRACTICE),
          entry(Action.SEE_PRACTICE_DETAILS, PRACTICE_ADMIN_OR_SUPPORT),
          entry(Action.CHANGE_PRACTICE_DETAILS, PRACTICE_ADMIN_OR_SUPPORT),
          entry(Action.CHANGE_REPLY_INBOX, PRACTICE_ADMIN_OR_SUPPORT),
          entry(Action.CONFIRM_REPLY_INBOX, PRACTICE_ADMIN_OR_SUPPORT),
          entry(Action.LIST_OWN_PEOPLE, PRACTICE_ADMIN_OR_SUPPORT),
          entry(Action.INVITE_TO_OWN_PRACTICE, PRACTICE_ADMIN_OR_SUPPORT),
          entry(Action.SEND_OWN_INVITATION_AGAIN, PRACTICE_ADMIN_OR_SUPPORT),
          entry(Action.CANCEL_OWN_INVITATION, PRACTICE_ADMIN_OR_SUPPORT),
          entry(Action.CHANGE_ROLE, PRACTICE_ADMIN_OR_SUPPORT),
          entry(Action.REMOVE_PERSON, PRACTICE_ADMIN_OR_SUPPORT),
          entry(Action.RESET_STAFF, PRACTICE_ADMIN_OR_SUPPORT),
          entry(Action.EMAIL_REPLY_INBOX_CODE, WORKER),
          entry(Action.EMAIL_PRACTICE_CHANGED, WORKER),
          entry(Action.EMAIL_FILE_CHANGED, WORKER),
          entry(Action.EMAIL_SCANS_LATE, WORKER),
          entry(Action.EMAIL_PRACTICE_STILL_SUSPENDED, WORKER),
          entry(Action.FIND_SHARED_ENTRY, PERSON_OF_PRACTICE),
          entry(Action.SEE_SHARED_ENTRY, PERSON_OF_PRACTICE),
          entry(Action.ADD_SHARED_ENTRY, PERSON_OF_PRACTICE),
          entry(Action.RECORD_SHARED_ENTRY_CALL, PERSON_OF_PRACTICE),
          entry(Action.DECIDE_SHARED_ENTRY_CALL, PERSON_OF_PRACTICE),
          entry(Action.CONFIRM_ADDRESS_AGAIN, PERSON_OF_PRACTICE),
          entry(Action.DECIDE_ADDRESS_AGAIN, PERSON_OF_PRACTICE),
          entry(Action.DECIDE_SHARED_ENTRY_CALL_OF_PRACTICE, SUPER_ADMIN),
          entry(Action.SEE_SHARED_ENTRY_CALLS, SUPER_ADMIN),
          entry(Action.CONFIRM_SHARED_ENTRY, WORKER),
          entry(Action.TAKE_ADDRESS_AGAIN, WORKER),
          entry(Action.PROPOSE_SHARED_ENTRY_CHANGE, PERSON_OF_PRACTICE),
          entry(Action.DECIDE_SHARED_ENTRY_CHANGE, PERSON_OF_PRACTICE),
          entry(Action.TAKE_BACK_SHARED_ENTRY_CHANGE, PERSON_OF_PRACTICE),
          entry(Action.DECIDE_SHARED_ENTRY_CHANGE_OF_PRACTICE, SUPER_ADMIN),
          entry(Action.REVERSE_SHARED_ENTRY_CHANGE, SUPER_ADMIN),
          entry(Action.SEE_SHARED_ENTRY_CHANGES, SUPER_ADMIN),
          entry(Action.SEE_WAITING_ENTRIES, SUPER_ADMIN),
          entry(Action.DECIDE_WAITING_ENTRY, SUPER_ADMIN),
          entry(Action.EMAIL_CHANGE_REMINDER, WORKER),
          entry(Action.EMAIL_ADDRESS_REPLACED, WORKER),
          entry(Action.END_OVERDUE_CHANGES, WORKER),
          entry(Action.NOTE_ADDRESS_CHANGES, WORKER),
          entry(Action.MOVE_REQUESTS_OF_ENTRY, WORKER),
          entry(Action.PREPARE_REQUEST, PERSON_OF_PRACTICE),
          entry(Action.SEE_REQUEST, PERSON_OF_PRACTICE),
          entry(Action.SEE_WHO_OPENED_REQUEST, PRACTICE_ADMIN),
          entry(Action.CHANGE_REQUEST, PERSON_OF_PRACTICE),
          entry(Action.SEND_REQUEST, PERSON_OF_PRACTICE),
          entry(Action.SEND_REQUEST_AGAIN, PERSON_OF_PRACTICE),
          entry(Action.UNDO_SENDING, PERSON_OF_PRACTICE),
          entry(Action.RESUME_REQUEST, PERSON_OF_PRACTICE),
          entry(Action.PAUSE_REMINDERS, PERSON_OF_PRACTICE),
          entry(Action.EXTEND_LINK, PERSON_OF_PRACTICE),
          entry(Action.ADD_NOTE, PERSON_OF_PRACTICE),
          entry(Action.DELETE_NOTE, PRACTICE_ADMIN),
          entry(Action.EMAIL_REQUEST, WORKER),
          entry(Action.LOCK_SENT_FILES, WORKER),
          entry(Action.CHECK_PRIVATE_PERSON, PERSON_OF_PRACTICE),
          entry(Action.CHECK_SIGNER, PERSON_OF_PRACTICE),
          entry(Action.SHOW_SIGNING_CODE, PERSON_OF_PRACTICE),
          entry(Action.USE_SIGNING_CODE, ANYONE),
          entry(Action.EMAIL_FORM, PERSON_OF_PRACTICE),
          entry(Action.OPEN_EMAILED_FORM, ANYONE),
          entry(Action.EMAIL_FORM_TO_SIGN, WORKER),
          entry(Action.LEAVE_SIGNING, ANYONE),
          entry(Action.GO_ON_SIGNING, SIGNER),
          entry(Action.SEE_WHAT_IS_SIGNED, CONFIRMED_SIGNER),
          entry(Action.RETURN_UNSIGNED, CONFIRMED_SIGNER),
          entry(Action.SIGN, CONFIRMED_SIGNER),
          entry(Action.SEE_WHETHER_SIGNED, ANYONE),
          entry(Action.USE_LINK, ANYONE),
          entry(Action.USE_REFERENCE, ANYONE),
          entry(Action.OPEN_LINK, LINK_HOLDER),
          entry(Action.GO_ON_WITH_LINK, LINK_HOLDER),
          entry(Action.SEE_WHAT_WAS_SENT, LINK_HOLDER),
          entry(Action.DOWNLOAD_WHAT_WAS_SIGNED, LINK_HOLDER),
          entry(Action.LEAVE_LINK, ANYONE),
          entry(Action.ANSWER_REQUEST, LINK_HOLDER),
          entry(Action.CHOOSE_REMINDER, LINK_HOLDER),
          entry(Action.SEE_WHETHER_ANSWERED, ANYONE),
          entry(Action.SEE_UPLOADS, LINK_HOLDER),
          entry(Action.UPLOAD_FILE, LINK_HOLDER),
          entry(Action.REMOVE_UPLOAD, LINK_HOLDER),
          entry(Action.SEND_RECORDS, LINK_HOLDER),
          entry(Action.REMOVE_UNSENT_UPLOADS, WORKER),
          entry(Action.RELEASE_RECORDS, WORKER),
          entry(Action.REMOVE_RELEASED_ORIGINALS, WORKER),
          entry(Action.EMAIL_SENDING_RECEIPT, WORKER),
          entry(Action.DOWNLOAD_RECORD, PERSON_OF_PRACTICE),
          entry(Action.EMAIL_RECORD_ARRIVED, WORKER),
          entry(Action.CONFIRM_FILES, PERSON_OF_PRACTICE),
          entry(Action.END_UNCONFIRMED_RECORDS, WORKER),
          entry(Action.BLOCK_FILES, PERSON_OF_PRACTICE),
          entry(Action.MOVE_AND_DELETE_BLOCKED_FILES, WORKER),
          entry(Action.EMAIL_FILES_BLOCKED, WORKER),
          entry(Action.EMAIL_FILES_BLOCKED_TO_SUPER_ADMIN, WORKER),
          entry(Action.EMAIL_ABOUT_RECORDS, WORKER),
          entry(Action.ASK_FOR_FILES_AFTER_COMPLETE, PERSON_OF_PRACTICE),
          entry(Action.SEE_RELEASE, ANYONE),
          entry(Action.ANSWER_INVITATION, ANYONE),
          entry(Action.LEAVE_OUT_UPLOAD, LINK_HOLDER),
          entry(Action.TAKE_BACK_UPLOADS, LINK_HOLDER),
          entry(Action.CONFIRM_FILE, LINK_HOLDER),
          entry(Action.EMAIL_ABOUT_UPLOADS, WORKER),
          entry(Action.CHECK_UPLOADS, WORKER),
          entry(Action.UNLOCK_LINK, PERSON_OF_PRACTICE),
          entry(Action.EMAIL_LINK_CODE, WORKER),
          entry(Action.WITHDRAW_REQUEST, PERSON_OF_PRACTICE),
          entry(Action.CLOSE_REQUEST, PERSON_OF_PRACTICE),
          entry(Action.REOPEN_REQUEST, PERSON_OF_PRACTICE),
          entry(Action.CHOOSE_CALL_AGAIN, PERSON_OF_PRACTICE),
          entry(Action.END_CALL_TO_PERSON, PERSON_OF_PRACTICE),
          entry(Action.EMAIL_REQUEST_ENDS_SOON, WORKER),
          entry(Action.EMAIL_LINK_ENDS_SOON, WORKER),
          entry(Action.EMAIL_REQUEST_ANSWERED, WORKER),
          entry(Action.EMAIL_REQUEST_ENDED, WORKER),
          entry(Action.EMAIL_REQUEST_REMINDER, WORKER),
          entry(Action.REMIND_OLD_PRACTICES, WORKER),
          entry(Action.CLEAR_PAST_DAYS, WORKER),
          entry(Action.END_OVERDUE_REQUESTS, WORKER),
          entry(Action.DELETE_UNSIGNED_REQUESTS, COMMAND),
          entry(Action.EMAIL_INVITATION, WORKER),
          entry(Action.EMAIL_ABOUT_SIGN_IN, WORKER),
          entry(Action.REMOVE_EXPIRED_SIGN_INS, WORKER),
          entry(Action.REMOVE_UNFINISHED_FILES, WORKER),
          entry(Action.CREATE_SUPER_ADMIN, COMMAND),
          entry(Action.RESET_SUPER_ADMIN, COMMAND),
          entry(Action.SEE_OWN_PASSKEYS, SUPER_ADMIN),
          entry(Action.CHANGE_OWN_PASSKEYS, SUPER_ADMIN),
          entry(Action.OPEN_PUBLIC_PAGE, ANYONE),
          // None of these has a page open.
          entry(Action.USE_PUBLIC_PAGE, LINK_HOLDER),
          entry(Action.SEE_OWN_PUBLIC_PAGE, PRACTICE_ADMIN_OR_SUPPORT),
          entry(Action.SWITCH_PUBLIC_PAGE_ON, PRACTICE_ADMIN),
          entry(Action.SWITCH_PUBLIC_PAGE_OFF, PRACTICE_ADMIN),
          entry(Action.SEE_PUBLIC_PAGE_OF_PRACTICE, SUPER_ADMIN),
          entry(Action.ADD_PUBLIC_PAGE_ADDRESS, SUPER_ADMIN),
          // As above: only whoever has the page open.
          entry(Action.SEARCH_FROM_PUBLIC_PAGE, LINK_HOLDER),
          entry(Action.CHECK_PUBLIC_FORM, LINK_HOLDER),
          entry(Action.ASK_FOR_PAGE_CODE, LINK_HOLDER),
          entry(Action.ENTER_PAGE_CODE, LINK_HOLDER),
          entry(Action.SIGN_ON_PUBLIC_PAGE, LINK_HOLDER),
          entry(Action.SEND_PAGE_CODE, WORKER),
          entry(Action.SEND_PAGE_FORM_SIGNED, WORKER),
          entry(Action.PRINT_FORM, PERSON_OF_PRACTICE),
          entry(Action.ATTACH_PAPER_FORM, PERSON_OF_PRACTICE),
          entry(Action.EMAIL_PRIVATE_PERSON, WORKER));

  private static PracticeState practice(boolean suspended, Product... switchedOn) {
    return new PracticeState(UUID.randomUUID(), suspended, ALL_CHECKS, true, Set.of(switchedOn));
  }

  private static Caller helperOf(PracticeState practice) {
    return new Caller.Helper(UUID.randomUUID(), UUID.randomUUID(), practice);
  }

  private static Caller signer(PracticeState practice, boolean isConfirmed) {
    return signer(GrantPurpose.SIGN_ON_TABLET, practice, isConfirmed);
  }

  private static Caller signer(GrantPurpose purpose, PracticeState practice, boolean isConfirmed) {
    return new Caller.GrantHolder(UUID.randomUUID(), purpose, practice, isConfirmed);
  }

  private static PracticeState checkedWith(Set<PracticeCheck> checks) {
    return new PracticeState(
        UUID.randomUUID(), false, checks, checks.equals(ALL_CHECKS), Set.of(TRANSFERS));
  }

  private final Gate gate = new Gate();

  @ParameterizedTest
  @EnumSource(Action.class)
  void decides(Action action) {
    assertThat(CALLERS.stream().map(caller -> gate.decide(caller, action)))
        .containsExactlyElementsOf(EXPECTED.get(action));
  }

  /** SUSPENDED and FORBIDDEN: the state of the practice gives the Super Admin nothing more. */
  @ParameterizedTest
  @EnumSource(Action.class)
  void whoeverHelpsAPracticeMayDoTheSameInEachCondition(Action action) {
    var expected = EXPECTED.get(action).get(10);
    for (var practice :
        List.of(
            checkedWith(Set.of()), practice(false), practice(true, TRANSFERS), practice(true))) {
      assertThat(gate.decide(helperOf(practice), action)).isEqualTo(expected);
    }
  }

  /** What a story adds by mistake for settings and accounts still needs the practice's state. */
  @Test
  void whoeverHelpsAPracticeDoesNoWorkForVisitorsOrSendsWhileItIsSuspended() {
    for (var work : Work.values()) {
      var needsMore = !Set.of(Work.NOT_OF_A_PRACTICE, Work.OPEN, Work.CLEAN_UP).contains(work);
      assertThat(gate.decide(helperOf(practice(true, TRANSFERS)), rule(Who.SUPPORT, work)))
          .isEqualTo(needsMore ? PRACTICE_SUSPENDED : ALLOWED);
    }
  }

  /** AD-2. The device changes nothing about what somebody may do. */
  @ParameterizedTest
  @EnumSource(Action.class)
  void whoeverSignsOnThePhoneOrFromAnEmailMayDoTheSameAsOnTheTablet(Action action) {
    for (var purpose : List.of(GrantPurpose.SIGN_ON_PHONE, GrantPurpose.SIGN_BY_EMAIL)) {
      for (var isConfirmed : List.of(false, true)) {
        for (var practice : List.of(practice(false, TRANSFERS), practice(true, TRANSFERS))) {
          assertThat(gate.decide(signer(purpose, practice, isConfirmed), action))
              .isEqualTo(
                  gate.decide(signer(GrantPurpose.SIGN_ON_TABLET, practice, isConfirmed), action));
        }
      }
    }
  }

  /** It opens one Request after the right code, and never what somebody signs. */
  @ParameterizedTest
  @EnumSource(Action.class)
  void whoeverHasAnUploadLinkMayDoOnlyWhatALinkIsFor(Action action) {
    for (var isConfirmed : List.of(false, true)) {
      var holder = signer(GrantPurpose.UPLOAD, practice(false, TRANSFERS), isConfirmed);
      var expected =
          switch (action.who()) {
            case ANYONE, LINK_HOLDER -> ALLOWED;
            case CONFIRMED_LINK_HOLDER -> isConfirmed ? ALLOWED : NOT_ALLOWED;
            default -> NOT_ALLOWED;
          };
      assertThat(gate.decide(holder, action)).isEqualTo(expected);
    }
  }

  /** G-10, and D-7: with transfers off, what was sent goes on. */
  @Test
  void aLinkOfASuspendedPracticeOpensNothing() {
    for (var action :
        List.of(
            Action.OPEN_LINK,
            Action.GO_ON_WITH_LINK,
            Action.SEE_WHAT_WAS_SENT,
            Action.DOWNLOAD_WHAT_WAS_SIGNED,
            Action.SEE_UPLOADS,
            Action.UPLOAD_FILE,
            Action.REMOVE_UPLOAD,
            Action.LEAVE_OUT_UPLOAD,
            Action.TAKE_BACK_UPLOADS,
            Action.CONFIRM_FILE,
            Action.SEND_RECORDS)) {
      assertThat(gate.decide(signer(GrantPurpose.UPLOAD, practice(true, TRANSFERS), true), action))
          .isEqualTo(PRACTICE_SUSPENDED);
      assertThat(gate.decide(signer(GrantPurpose.UPLOAD, practice(false), true), action))
          .isEqualTo(ALLOWED);
    }
    var worker = new Caller.Worker(practice(true, TRANSFERS));
    assertThat(gate.decide(worker, Action.EMAIL_LINK_CODE)).isEqualTo(PRACTICE_SUSPENDED);
  }

  /** FR-1. Whoever asks, and whatever else is in order. */
  @ParameterizedTest
  @EnumSource(
      value = Role.class,
      names = {"PRACTICE_ADMIN", "STAFF"})
  void aPracticeThatNobodyCheckedSendsNoRequests(Role role) {
    var practice = checkedWith(Set.of());
    var person = new Caller.Person(UUID.randomUUID(), role, practice);
    assertThat(gate.decide(person, Action.SEND_REQUEST)).isEqualTo(PRACTICE_NOT_CHECKED);
    assertThat(gate.decide(person, Action.SEE_OWN_PRACTICE)).isEqualTo(ALLOWED);
  }

  /** PARTLY and CHECKED: each of the eight combinations, for everybody who could send. */
  @Test
  void onlyAllThreeChecksLetAPracticeSend() {
    var combinations =
        Stream.of(
                Set.<PracticeCheck>of(),
                Set.of(ABN),
                Set.of(LISTING),
                Set.of(CALL),
                Set.of(ABN, LISTING),
                Set.of(ABN, CALL),
                Set.of(LISTING, CALL),
                Set.of(ABN, LISTING, CALL))
            .map(GateTest::checkedWith)
            .toList();
    for (var practice : combinations) {
      var isChecked = practice.checks().size() == 3;
      var expected = isChecked ? ALLOWED : PRACTICE_NOT_CHECKED;
      for (var role : List.of(Role.PRACTICE_ADMIN, Role.STAFF)) {
        assertThat(
                gate.decide(
                    new Caller.Person(UUID.randomUUID(), role, practice), Action.SEND_REQUEST))
            .as("%s, %s", role, practice.checks())
            .isEqualTo(expected);
        assertThat(
                gate.decide(
                    new Caller.Person(UUID.randomUUID(), role, practice),
                    Action.SEND_REQUEST_AGAIN))
            .isEqualTo(expected);
      }
      // Also a worker that sends later, and any other way that a story adds.
      assertThat(gate.decide(new Caller.Worker(practice), rule(Who.WORKER, Work.SENDING)))
          .isEqualTo(expected);
      // The reason: exactly those that are missing.
      assertThat(ALL_CHECKS)
          .allMatch(check ->
              practice.missingChecks().contains(check) != practice.checks().contains(check));
    }
    assertThat(combinations).filteredOn(one -> one.missingChecks().isEmpty()).hasSize(1);
  }

  @Test
  void aPersonWithoutAKnownRoleMayDoNothingOfTheSuperAdmin() {
    assertThat(gate.decide(new Caller.Person(UUID.randomUUID(), null, null), Action.SIGN_OUT))
        .isEqualTo(NOT_ALLOWED);
  }

  /** For each kind of work, also those that no action has yet. */
  @ParameterizedTest
  @EnumSource(Work.class)
  void onlyWhoWorksForAPracticeDoesTheWorkOfOne(Work work) {
    var who =
        List.of(
            Who.ANYONE,
            Who.ANY_SESSION,
            Who.SIGNED_IN,
            Who.SERVER_COMMAND,
            Who.SUPER_ADMIN,
            Who.PRACTICE_ADMIN,
            Who.SIGNER,
            Who.CONFIRMED_SIGNER,
            Who.WORKER);
    var ofAPractice =
        CALLERS.stream()
            .filter(caller ->
                caller instanceof Caller.Worker
                    || caller instanceof Caller.GrantHolder
                    || caller instanceof Caller.Helper
                    || caller instanceof Caller.Person person && person.practice() != null)
            .toList();
    assertThat(ofAPractice).hasSize(6);
    for (var caller : CALLERS) {
      for (var one : who) {
        var withoutPractice = gate.decide(caller, rule(one, Work.NOT_OF_A_PRACTICE));
        assertThat(gate.decide(caller, rule(one, work)))
            .as("%s, %s", caller, one)
            .isEqualTo(
                work == Work.NOT_OF_A_PRACTICE
                        || withoutPractice != ALLOWED
                        || ofAPractice.contains(caller)
                    ? withoutPractice
                    : NOT_ALLOWED);
      }
    }
  }

  @Test
  void theKindOfWorkIsAskedForEachPerson() {
    var suspended = new Caller.Person(UUID.randomUUID(), Role.STAFF, practice(true, TRANSFERS));
    var switchedOff = new Caller.Person(UUID.randomUUID(), Role.STAFF, practice(false));

    assertThat(gate.decide(suspended, rule(Who.ANY_SESSION, Work.OPEN)))
        .isEqualTo(PRACTICE_SUSPENDED);
    assertThat(gate.decide(switchedOff, rule(Who.ANY_SESSION, Work.NEW))).isEqualTo(PRODUCT_OFF);
    // Who somebody is comes first.
    assertThat(gate.decide(suspended, rule(Who.SUPER_ADMIN, Work.NEW))).isEqualTo(NOT_ALLOWED);
  }

  private static Gate.Rule rule(Who who, Work work) {
    return new Gate.Rule() {
      @Override
      public Who who() {
        return who;
      }

      @Override
      public Work work() {
        return work;
      }
    };
  }

  /**
   * Whoever may open a Request sees the names, sizes and hints of its files, and has the buttons
   * for them. So nobody may get one without the other.
   */
  @Test
  void whoeverOpensARequestMayDownloadItsFilesAndNobodyElse() {
    for (var suspended : List.of(false, true)) {
      var practice = practice(suspended, TRANSFERS);
      var callers = new ArrayList<>(CALLERS);
      callers.add(new Caller.Person(UUID.randomUUID(), Role.PRACTICE_ADMIN, practice));
      callers.add(new Caller.Person(UUID.randomUUID(), Role.STAFF, practice));
      callers.add(new Caller.Worker(practice));
      callers.add(signer(practice, true));
      callers.add(helperOf(practice));
      // With the product switched off, and before anybody checked the practice.
      callers.add(new Caller.Person(UUID.randomUUID(), Role.STAFF, practice(suspended)));
      callers.add(
          new Caller.Person(
              UUID.randomUUID(),
              Role.STAFF,
              new PracticeState(UUID.randomUUID(), suspended, Set.of(), true, Set.of(TRANSFERS))));
      for (var caller : callers) {
        assertThat(gate.decide(caller, Action.DOWNLOAD_RECORD))
            .as("%s, suspended: %s", caller, suspended)
            .isEqualTo(gate.decide(caller, Action.SEE_REQUEST));
      }
    }
  }

  /** The table of AD-4: normal, product switched off, suspended, and suspended with it off. */
  @ParameterizedTest
  @EnumSource(Work.class)
  void theConditionOfThePracticeDecides(Work work) {
    var expected =
        switch (work) {
          case NOT_OF_A_PRACTICE, CLEAN_UP -> List.of(ALLOWED, ALLOWED, ALLOWED, ALLOWED);
          case NEW, SENDING, NEW_FROM_VISITORS ->
              List.of(ALLOWED, PRODUCT_OFF, PRACTICE_SUSPENDED, PRACTICE_SUSPENDED);
          case OPEN, SENDING_AGAIN, SHOWN_TO_VISITORS ->
              List.of(ALLOWED, ALLOWED, PRACTICE_SUSPENDED, PRACTICE_SUSPENDED);
        };
    assertThat(
            Stream.of(
                    practice(false, TRANSFERS),
                    practice(false),
                    practice(true, TRANSFERS),
                    practice(true))
                .map(work::decide))
        .containsExactlyElementsOf(expected);
    var unchecked = checkedWith(Set.of());
    assertThat(work.decide(unchecked))
        .isEqualTo(
            work == Work.SENDING
                    || work == Work.SENDING_AGAIN
                    || work == Work.SHOWN_TO_VISITORS
                    || work == Work.NEW_FROM_VISITORS
                ? PRACTICE_NOT_CHECKED
                : ALLOWED);
    assertThat(work.decide(null)).isEqualTo(work == Work.NOT_OF_A_PRACTICE ? ALLOWED : NOT_ALLOWED);
  }

  /** Anybody can prepare before the check. With transfers off, only what is there can go on. */
  @Test
  void whatThePracticeCanDoWithRequests() {
    var unchecked = new Caller.Person(UUID.randomUUID(), Role.STAFF, checkedWith(Set.of()));
    var switchedOff = new Caller.Person(UUID.randomUUID(), Role.STAFF, practice(false));
    var suspended = new Caller.Person(UUID.randomUUID(), Role.STAFF, practice(true, TRANSFERS));
    for (var action :
        List.of(
            Action.PREPARE_REQUEST,
            Action.SEE_REQUEST,
            Action.CHANGE_REQUEST,
            Action.WITHDRAW_REQUEST,
            Action.CLOSE_REQUEST,
            Action.REOPEN_REQUEST,
            Action.CHECK_PRIVATE_PERSON,
            Action.CHECK_SIGNER,
            Action.ADD_NOTE)) {
      assertThat(gate.decide(unchecked, action)).isEqualTo(ALLOWED);
      assertThat(gate.decide(suspended, action)).isEqualTo(PRACTICE_SUSPENDED);
      assertThat(gate.decide(switchedOff, action))
          .isEqualTo(
              action == Action.PREPARE_REQUEST || action == Action.REOPEN_REQUEST
                  ? PRODUCT_OFF
                  : ALLOWED);
    }
    var admin =
        new Caller.Person(UUID.randomUUID(), Role.PRACTICE_ADMIN, practice(true, TRANSFERS));
    assertThat(gate.decide(admin, Action.SEE_WHO_OPENED_REQUEST)).isEqualTo(PRACTICE_SUSPENDED);
    assertThat(gate.decide(admin, Action.DELETE_NOTE)).isEqualTo(PRACTICE_SUSPENDED);
  }

  /**
   * D-7: the form shows the name and phone number that were checked last, so one check of all three
   * is enough, also when it doesn't count any more. With transfers off, it can still be signed.
   */
  @Test
  void aFormIsShownOnlyForAPracticeThatWasCheckedOnce() {
    var changedSince = new PracticeState(UUID.randomUUID(), false, Set.of(), true, Set.of());
    var partly = new PracticeState(UUID.randomUUID(), false, Set.of(ABN, CALL), false, Set.of());
    for (var action :
        List.of(
            Action.GO_ON_SIGNING,
            Action.SEE_WHAT_IS_SIGNED,
            Action.RETURN_UNSIGNED,
            Action.SIGN,
            Action.SHOW_SIGNING_CODE,
            Action.EMAIL_FORM)) {
      assertThat(gate.decide(whoDoes(action, changedSince), action)).isEqualTo(ALLOWED);
      assertThat(gate.decide(whoDoes(action, partly), action)).isEqualTo(PRACTICE_NOT_CHECKED);
      assertThat(gate.decide(whoDoes(action, practice(true, TRANSFERS)), action))
          .isEqualTo(PRACTICE_SUSPENDED);
    }
  }

  /** Before the right answer, a visitor could be anybody. So the reason isn't said. */
  @Test
  void whoeverHasNotAnsweredYetDoesNotLearnWhatIsTheMatter() {
    var unchecked = new PracticeState(UUID.randomUUID(), false, Set.of(), false, Set.of());
    for (var practice : List.of(unchecked, practice(true, TRANSFERS))) {
      assertThat(gate.decide(signer(practice, false), Action.GO_ON_SIGNING))
          .isEqualTo(Decision.NOT_POSSIBLE_NOW);
    }
  }

  /** It is no session of a person and no grant, so it opens nothing else. */
  @ParameterizedTest
  @EnumSource(Action.class)
  void whoeverHasAPublicPageOpenMayDoOnlyWhatThePageIsFor(Action action) {
    var visitor = new Caller.PageVisitor(UUID.randomUUID(), practice(false, TRANSFERS));
    assertThat(gate.decide(visitor, action))
        .isEqualTo(
            switch (action.who()) {
              case ANYONE, PAGE_VISITOR -> ALLOWED;
              default -> NOT_ALLOWED;
            });
    // The right code for the address opens one thing more.
    var confirmed = new Caller.PageVisitor(UUID.randomUUID(), practice(false, TRANSFERS), true);
    assertThat(gate.decide(confirmed, action))
        .isEqualTo(
            switch (action.who()) {
              case ANYONE, PAGE_VISITOR, CONFIRMED_PAGE_VISITOR -> ALLOWED;
              default -> NOT_ALLOWED;
            });
  }

  /** G-21: whatever the reason, and also for an address that nobody has, it is the same answer. */
  @Test
  void whoeverHasAPublicPageOpenNeverLearnsWhatIsTheMatter() {
    var never = new PracticeState(UUID.randomUUID(), false, Set.of(ABN), false, Set.of(TRANSFERS));
    for (var practice :
        Stream.of(never, practice(true, TRANSFERS), practice(false), practice(true), null)
            .toList()) {
      for (var action :
          List.of(
              Action.USE_PUBLIC_PAGE,
              Action.SEARCH_FROM_PUBLIC_PAGE,
              Action.CHECK_PUBLIC_FORM,
              Action.ASK_FOR_PAGE_CODE,
              Action.ENTER_PAGE_CODE,
              Action.SIGN_ON_PUBLIC_PAGE)) {
        for (var isConfirmed : List.of(true, false)) {
          var visitor = new Caller.PageVisitor(UUID.randomUUID(), practice, isConfirmed);
          // Whoever confirmed nothing can't sign anywhere, and that says nothing about the page.
          var isNeverAllowed = action == Action.SIGN_ON_PUBLIC_PAGE && !isConfirmed;
          assertThat(gate.decide(visitor, action))
              .isEqualTo(isNeverAllowed ? NOT_ALLOWED : Decision.NOT_POSSIBLE_NOW);
        }
      }
    }
    // One check of all three is enough, also when it doesn't count any more.
    var changedSince =
        new PracticeState(UUID.randomUUID(), false, Set.of(), true, Set.of(TRANSFERS));
    assertThat(
            gate.decide(
                new Caller.PageVisitor(UUID.randomUUID(), changedSince), Action.USE_PUBLIC_PAGE))
        .isEqualTo(ALLOWED);
    assertThat(
            gate.decide(
                new Caller.Person(UUID.randomUUID(), Role.PRACTICE_ADMIN, changedSince),
                Action.SWITCH_PUBLIC_PAGE_ON))
        .isEqualTo(PRACTICE_NOT_CHECKED);
  }

  private static Caller whoDoes(Action action, PracticeState practice) {
    return action == Action.SHOW_SIGNING_CODE || action == Action.EMAIL_FORM
        ? new Caller.Person(UUID.randomUUID(), Role.STAFF, practice)
        : signer(practice, true);
  }

  /** An invitation comes from the platform, but a code is for the practice itself. */
  @Test
  void noCodeLeavesForASuspendedPractice() {
    var worker = new Caller.Worker(practice(true, TRANSFERS));
    assertThat(gate.decide(worker, Action.EMAIL_REPLY_INBOX_CODE)).isEqualTo(PRACTICE_SUSPENDED);
    assertThat(gate.decide(worker, Action.EMAIL_INVITATION)).isEqualTo(ALLOWED);
  }
}
