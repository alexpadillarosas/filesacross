package com.filesacross.core.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class SettingTest {

  @Test
  void theNumbersOfTheProductRequirements() {
    assertRange(Setting.WRONG_SIGN_IN_TRIES, 5, 3, 10);
    assertRange(Setting.SIGN_IN_LOCK, 15, 5, 60);
    assertRange(Setting.SESSION_LENGTH, 8, 1, 12);
    assertRange(Setting.SESSION_WARNING, 10, 2, 30);
    assertRange(Setting.REMEMBERED_COMPUTER, 30, 0, 30);
    assertRange(Setting.REMEMBERED_COMPUTER_OF_SUPER_ADMIN, 7, 0, 30);
    assertRange(Setting.RECOVERY_CODES, 10, 10, 10);
    assertRange(Setting.INVITATION, 7, 1, 30);
    assertRange(Setting.INVITATION_EMAILS_PER_DAY, 30, 10, 200);
    assertRange(Setting.RESET_LINK, 24, 1, 72);
    assertRange(Setting.RESET_CALL, 60, 15, 240);
    assertRange(Setting.RESET_LINKS_PER_PERSON, 5, 2, 20);
    assertRange(Setting.RESET_LINKS_PER_PRACTICE, 30, 10, 200);
    assertRange(Setting.PASSWORD_CHANGES_PER_DAY, 5, 3, 20);
    assertRange(Setting.HELP_IDLE, 60, 5, 60);
    assertThat(Setting.HELP_IDLE.type()).isEqualTo(Setting.Type.MINUTES);
    assertThat(Setting.HELP_IDLE.changedBy()).isEqualTo(Setting.ChangedBy.SUPER_ADMIN);
    assertRange(Setting.EMAILED_CODE, 20, 5, 30);
    assertRange(Setting.EMAILED_CODES_PER_HOUR, 3, 1, 5);
    assertRange(Setting.WRONG_EMAILED_CODE_TRIES, 5, 3, 5);
    assertRange(Setting.WRONG_LINK_CODES_BY_NETWORK, 20, 10, 50);
    assertRange(Setting.LINK_CODE_BLOCK, 60, 30, 240);
    assertRange(Setting.WRONG_LINK_CODES_UNTIL_LOCK, 20, 10, 50);
    assertRange(Setting.LINK_IDLE, 60, 15, 120);
    assertRange(Setting.LINK_WARNING, 1, 1, 5);
    assertRange(Setting.REMEMBERED_BROWSER, 30, 0, 30);
    assertThat(Setting.LINK_CODE_BLOCK.type()).isEqualTo(Setting.Type.MINUTES);
    assertThat(Setting.LINK_IDLE.type()).isEqualTo(Setting.Type.MINUTES);
    assertThat(Setting.LINK_WARNING.type()).isEqualTo(Setting.Type.MINUTES);
    assertThat(Setting.REMEMBERED_BROWSER.type()).isEqualTo(Setting.Type.DAYS);
    assertRange(Setting.SHARED_ENTRIES_PER_DAY, 30, 5, 200);
    assertRange(Setting.SHARED_ENTRY_CALLS_PER_DAY, 50, 10, 500);
    assertRange(Setting.RECIPIENTS_PER_FORM, 10, 1, 20);
    assertRange(Setting.NEW_REQUESTS_PER_DAY, 500, 100, 5000);
    assertRange(Setting.PASSKEY_CHALLENGE, 5, 2, 10);
    assertRange(Setting.REQUEST_OPENINGS_PER_DAY, 1000, 200, 10_000);
    assertRange(Setting.SIGNING_CODE, 10, 2, 30);
    assertRange(Setting.SIGNING_CODES_PER_DAY, 50, 20, 200);
    assertRange(Setting.WRONG_SIGNING_ANSWERS, 5, 3, 5);
    assertRange(Setting.TABLET_IDLE, 5, 2, 15);
    assertRange(Setting.PHONE_IDLE, 30, 10, 60);
    assertRange(Setting.SIGNING_LONGEST, 60, 15, 240);
    assertRange(Setting.SIGNING_WARNING, 1, 1, 5);
    assertRange(Setting.UNFINISHED_FILES, 20, 5, 100);
    assertRange(Setting.REQUEST_TO_SIGN, 14, 1, 60);
    assertRange(Setting.REQUEST_TO_SEND, 6, 1, 12);
    assertRange(Setting.REQUEST_WARNING, 7, 1, 30);
    assertRange(Setting.UNSIGNED_REQUEST_KEPT, 30, 7, 90);
    assertRange(Setting.TIME_TO_UNDO, 10, 5, 60);
    assertRange(Setting.SENDINGS_PER_DAY, 20, 5, 100);
    assertRange(Setting.SENT_PER_DAY, 3, 1, 10);
    assertRange(Setting.UPLOAD_LINK, 60, 14, 180);
    assertRange(Setting.OPEN_LIST_REFRESH, 15, 5, 60);
    assertRange(Setting.NOTES_PER_DAY, 50, 5, 500);
    assertThat(Setting.NOTES_PER_DAY.type()).isEqualTo(Setting.Type.COUNT);
    assertThat(Setting.OPEN_LIST_REFRESH.type()).isEqualTo(Setting.Type.SECONDS);
    assertThat(Setting.TIME_TO_UNDO.type()).isEqualTo(Setting.Type.SECONDS);
    assertThat(Setting.UPLOAD_LINK.type()).isEqualTo(Setting.Type.DAYS);
    assertThat(Setting.UPLOAD_LINK.behaviour()).isEqualTo(Setting.Behaviour.FIXED_AT_START);
    assertThat(Setting.REQUEST_TO_SIGN.type()).isEqualTo(Setting.Type.DAYS);
    assertThat(Setting.REQUEST_TO_SEND.type()).isEqualTo(Setting.Type.MONTHS);
    assertThat(Setting.REQUEST_WARNING.type()).isEqualTo(Setting.Type.DAYS);
    assertThat(Setting.UNSIGNED_REQUEST_KEPT.type()).isEqualTo(Setting.Type.DAYS);
    assertThat(Setting.SIGNING_LONGEST.type()).isEqualTo(Setting.Type.MINUTES);
    assertThat(Setting.SIGNING_CODE.type()).isEqualTo(Setting.Type.MINUTES);
    assertThat(Setting.TABLET_IDLE.type()).isEqualTo(Setting.Type.MINUTES);
    assertThat(Setting.PHONE_IDLE.type()).isEqualTo(Setting.Type.MINUTES);
    assertThat(Setting.PHONE_IDLE.changedBy()).isEqualTo(Setting.ChangedBy.SUPER_ADMIN);
    assertThat(Setting.SIGNING_WARNING.type()).isEqualTo(Setting.Type.MINUTES);
    assertThat(Setting.EMAILED_CODE.type()).isEqualTo(Setting.Type.MINUTES);
    assertThat(Setting.PASSKEY_CHALLENGE.type()).isEqualTo(Setting.Type.MINUTES);
    assertThat(Setting.INVITATION.type()).isEqualTo(Setting.Type.DAYS);
    assertThat(Setting.REMEMBERED_COMPUTER.type()).isEqualTo(Setting.Type.DAYS);
    assertThat(Setting.SIGN_IN_LOCK.type()).isEqualTo(Setting.Type.MINUTES);
    assertThat(Setting.SESSION_LENGTH.type()).isEqualTo(Setting.Type.HOURS);
    assertThat(Setting.RESET_LINK.type()).isEqualTo(Setting.Type.HOURS);
    assertThat(Setting.RESET_CALL.type()).isEqualTo(Setting.Type.MINUTES);
    assertRange(Setting.WHO_MAY_CONFIRM, 1, 1, 2);
    assertThat(Setting.WHO_MAY_CONFIRM.type()).isEqualTo(Setting.Type.CHOICE);
    // The end begins later than the reminder does, so that one of it always fits.
    assertRange(Setting.CHANGE_REMINDER, 1, 1, 7);
    assertRange(Setting.CHANGE_TIME_OUT, 3, 2, 14);
    assertThat(Setting.CHANGE_REMINDER.type()).isEqualTo(Setting.Type.DAYS);
    assertThat(Setting.CHANGE_TIME_OUT.type()).isEqualTo(Setting.Type.DAYS);
    assertRange(Setting.UPLOAD_SIZE, 500, 100, 1000);
    assertRange(Setting.UPLOAD_FILES, 100, 10, 500);
    assertRange(Setting.UPLOAD_SIZE_PER_DAY, 2000, 500, 10_000);
    assertRange(Setting.UPLOADS_PER_DAY, 300, 50, 1000);
    assertRange(Setting.UNSENT_UPLOAD, 24, 1, 72);
    assertThat(Setting.UPLOAD_SIZE.type()).isEqualTo(Setting.Type.MEGABYTES);
    assertThat(Setting.UPLOAD_SIZE_PER_DAY.type()).isEqualTo(Setting.Type.MEGABYTES);
    assertThat(Setting.UNSENT_UPLOAD.type()).isEqualTo(Setting.Type.HOURS);
    assertThat(Setting.UNSENT_UPLOAD.behaviour()).isEqualTo(Setting.Behaviour.FIXED_AT_START);
    for (var accepted :
        List.of(
            Setting.ACCEPT_PDF,
            Setting.ACCEPT_PNG,
            Setting.ACCEPT_JPG,
            Setting.ACCEPT_TIFF,
            Setting.ACCEPT_XML,
            Setting.ACCEPT_ZIP)) {
      assertRange(accepted, 1, 1, 2);
      assertThat(accepted.type()).isEqualTo(Setting.Type.CHOICE);
    }
    assertRange(Setting.SCAN_LATE, 30, 10, 240);
    assertRange(Setting.SCAN_TRIES, 5, 1, 10);
    assertRange(Setting.UNPACKED_SIZE, 2048, 256, 4096);
    assertRange(Setting.PAPER_SIZE, 20, 5, 30);
    assertRange(Setting.PAPER_SCANS_PER_DAY, 20, 5, 100);
    assertRange(Setting.UNPACKED_FILES, 5000, 100, 10_000);
    assertRange(Setting.UNPACKED_LEVELS, 3, 1, 5);
    assertRange(Setting.CHECK_TIME, 5, 1, 10);
    assertRange(Setting.CHECK_DELAY_TOLD, 4, 1, 24);
    assertRange(Setting.LONGEST_CHECK, 7, 2, 7);
    assertRange(Setting.QUESTION_EMAIL, 5, 0, 60);
    assertRange(Setting.QUESTION_UNANSWERED, 72, 24, 72);
    assertRange(Setting.SEARCHED_PAGES, 20_000, 100, 20_000);
    assertRange(Setting.SEARCHED_LETTERS, 50_000, 5_000, 50_000);
    assertThat(Setting.CHECK_DELAY_TOLD.type()).isEqualTo(Setting.Type.HOURS);
    assertThat(Setting.LONGEST_CHECK.type()).isEqualTo(Setting.Type.DAYS);
    assertThat(Setting.QUESTION_EMAIL.type()).isEqualTo(Setting.Type.MINUTES);
    assertThat(Setting.QUESTION_UNANSWERED.type()).isEqualTo(Setting.Type.HOURS);
    assertThat(Setting.SCAN_LATE.type()).isEqualTo(Setting.Type.MINUTES);
    assertThat(Setting.UNPACKED_SIZE.type()).isEqualTo(Setting.Type.MEGABYTES);
    assertThat(Setting.CHECK_TIME.type()).isEqualTo(Setting.Type.MINUTES);
    // 2 leaves out a sentence, which protects nothing.
    assertRange(Setting.NO_USB_STICKS, 1, 1, 2);
    assertThat(Setting.NO_USB_STICKS.type()).isEqualTo(Setting.Type.CHOICE);
    assertRange(Setting.REMINDER_INTERVAL, 5, 2, 30);
    assertRange(Setting.REMINDERS, 4, 0, 10);
    assertRange(Setting.REMINDER_HOUR, 9, 8, 11);
    assertRange(Setting.REMINDERS_PER_MORNING, 10, 1, 50);
    assertThat(Setting.REMINDER_INTERVAL.type()).isEqualTo(Setting.Type.DAYS);
    assertRange(Setting.LATEST_CHOSEN_REMINDER, 30, 7, 60);
    assertRange(Setting.LINK_AFTER_PAUSE, 14, 7, 30);
    // The database refuses every end after 180 days, so it can't be more.
    assertRange(Setting.LONGEST_LINK, 180, 60, 180);
    assertRange(Setting.DATE_CHANGES_PER_DAY, 10, 5, 50);
    for (var setting :
        List.of(Setting.LATEST_CHOSEN_REMINDER, Setting.LINK_AFTER_PAUSE, Setting.LONGEST_LINK)) {
      assertThat(setting.type()).isEqualTo(Setting.Type.DAYS);
    }
    assertThat(Setting.LINK_AFTER_PAUSE.changedBy()).isEqualTo(Setting.ChangedBy.PRACTICE_ADMIN);
    assertThat(Setting.LONGEST_LINK.changedBy()).isEqualTo(Setting.ChangedBy.SUPER_ADMIN);
    assertThat(Setting.DATE_CHANGES_PER_DAY.changedBy()).isEqualTo(Setting.ChangedBy.SUPER_ADMIN);
    assertRange(Setting.EMAILED_FORM, 14, 1, 60);
    assertRange(Setting.FORM_EMAILS_PER_DAY, 3, 1, 10);
    assertRange(Setting.FORM_EMAILS_PER_PRACTICE, 100, 20, 500);
    assertThat(Setting.EMAILED_FORM.type()).isEqualTo(Setting.Type.DAYS);
    assertThat(Setting.EMAILED_FORM.behaviour()).isEqualTo(Setting.Behaviour.FIXED_AT_START);
    assertRange(Setting.DOWNLOADS_PER_DAY, 600, 100, 3000);
    // One person gets half of them: the largest delivery three times, at the start and at the most.
    assertThat(Setting.DOWNLOADS_PER_DAY.startingValue() / 2)
        .isGreaterThanOrEqualTo(3 * Setting.UPLOAD_FILES.startingValue());
    assertThat(Setting.DOWNLOADS_PER_DAY.highest() / 2)
        .isGreaterThanOrEqualTo(3 * Setting.UPLOAD_FILES.highest());
    assertThat(Setting.DOWNLOADS_PER_DAY.changedBy()).isEqualTo(Setting.ChangedBy.SUPER_ADMIN);
    assertThat(Setting.DOWNLOADS_PER_DAY.behaviour()).isEqualTo(Setting.Behaviour.LIVE);
    assertRange(Setting.UPLOAD_LINK_EXTENSION, 30, 7, 60);
    assertRange(Setting.UPLOAD_LINK_WARNING, 7, 1, 30);
    for (var setting : List.of(Setting.UPLOAD_LINK_EXTENSION, Setting.UPLOAD_LINK_WARNING)) {
      assertThat(setting.type()).isEqualTo(Setting.Type.DAYS);
      assertThat(setting.changedBy()).isEqualTo(Setting.ChangedBy.PRACTICE_ADMIN);
      assertThat(setting.behaviour()).isEqualTo(Setting.Behaviour.LIVE);
    }
    assertRange(Setting.NOT_OPENED_CALL, 3, 1, 10);
    assertRange(Setting.LATEST_CALL_AGAIN, 14, 1, 30);
    assertRange(Setting.PROBLEM_MESSAGES_PER_DAY, 1, 1, 3);
    assertRange(Setting.WRONG_PATIENT_KEPT, 7, 1, 30);
    assertThat(Setting.WRONG_PATIENT_KEPT.type()).isEqualTo(Setting.Type.DAYS);
    assertThat(Setting.WRONG_PATIENT_KEPT.changedBy()).isEqualTo(Setting.ChangedBy.SUPER_ADMIN);
    assertThat(Setting.WRONG_PATIENT_KEPT.behaviour()).isEqualTo(Setting.Behaviour.FIXED_AT_START);
    assertThat(Setting.PROBLEM_MESSAGES_PER_DAY.changedBy())
        .isEqualTo(Setting.ChangedBy.SUPER_ADMIN);
    assertThat(Setting.NOT_OPENED_CALL.type()).isEqualTo(Setting.Type.COUNT);
    assertThat(Setting.LATEST_CALL_AGAIN.type()).isEqualTo(Setting.Type.DAYS);
    for (var setting : List.of(Setting.NOT_OPENED_CALL, Setting.LATEST_CALL_AGAIN)) {
      assertThat(setting.changedBy()).isEqualTo(Setting.ChangedBy.PRACTICE_ADMIN);
      assertThat(setting.behaviour()).isEqualTo(Setting.Behaviour.LIVE);
    }
    assertRange(Setting.PAGE_SEARCHES_PER_BROWSER, 100, 30, 300);
    assertRange(Setting.PAGE_SEARCHES_PER_NETWORK, 1000, 300, 5000);
    assertRange(Setting.PAGE_SEARCHES_PER_WIDE_NETWORK, 5000, 5000, 50_000);
    for (var setting :
        List.of(
            Setting.PAGE_SEARCHES_PER_BROWSER,
            Setting.PAGE_SEARCHES_PER_NETWORK,
            Setting.PAGE_SEARCHES_PER_WIDE_NETWORK)) {
      assertThat(setting.type()).isEqualTo(Setting.Type.COUNT);
      assertThat(setting.behaviour()).isEqualTo(Setting.Behaviour.LIVE);
      assertThat(setting.changedBy()).isEqualTo(Setting.ChangedBy.SUPER_ADMIN);
    }
    // So one browser never uses up what a whole connection has.
    assertThat(Setting.PAGE_SEARCHES_PER_BROWSER.highest())
        .isLessThanOrEqualTo(Setting.PAGE_SEARCHES_PER_NETWORK.lowest());
    assertThat(Setting.PAGE_SEARCHES_PER_NETWORK.highest())
        .isLessThanOrEqualTo(Setting.PAGE_SEARCHES_PER_WIDE_NETWORK.lowest());
    assertRange(Setting.PAGE_CODE, 10, 5, 30);
    assertRange(Setting.PAGE_CODES_PER_BROWSER, 5, 3, 10);
    assertRange(Setting.PAGE_CODES_PER_NETWORK, 30, 10, 200);
    assertRange(Setting.PAGE_CODES_PER_WIDE_NETWORK, 90, 30, 200);
    assertRange(Setting.PAGE_CODES_PER_PAGE, 60, 20, 300);
    assertRange(Setting.PAGE_CODES_OF_ALL, 300, 100, 3000);
    assertRange(Setting.PAGE_CODES_PER_ADDRESS, 3, 1, 5);
    assertRange(Setting.PAGE_CODES_PER_ADDRESS_PER_DAY, 10, 3, 20);
    assertRange(Setting.WRONG_PAGE_CODES, 5, 3, 5);
    assertRange(Setting.WRONG_PAGE_CODES_BY_NETWORK, 20, 10, 50);
    assertRange(Setting.WRONG_PAGE_CODES_BY_WIDE_NETWORK, 60, 20, 150);
    assertRange(Setting.PAGE_CODE_BLOCK, 60, 30, 240);
    assertThat(Setting.values())
        .filteredOn(one -> one.name().contains("PAGE_CODE"))
        .hasSize(12)
        .allMatch(one -> one.changedBy() == Setting.ChangedBy.SUPER_ADMIN)
        .allMatch(one -> one.behaviour() == Setting.Behaviour.LIVE);
  }

  private static void assertRange(Setting setting, int start, int lowest, int highest) {
    assertThat(setting.startingValue()).isEqualTo(start);
    assertThat(setting.lowest()).isEqualTo(lowest);
    assertThat(setting.highest()).isEqualTo(highest);
  }

  /** Q-18: no value of any setting means "off". */
  @ParameterizedTest
  @EnumSource(
      value = Setting.class,
      mode = EnumSource.Mode.EXCLUDE,
      names = {
        "REMEMBERED_COMPUTER",
        "REMEMBERED_COMPUTER_OF_SUPER_ADMIN",
        "REMEMBERED_BROWSER",
        // A practice may prefer to phone.
        "REMINDERS",
        "QUESTION_EMAIL"
      })
  void noneCanSwitchAProtectionOff(Setting setting) {
    assertThat(setting.lowest()).isPositive();
    assertThat(setting.allows(0)).isFalse();
    assertThat(setting.allows(-1)).isFalse();
    assertThat(setting.allows(Integer.MAX_VALUE)).isFalse();
  }

  /**
   * Remembering a computer or a browser is no protection: 0 means that no more are remembered, and
   * that the ones that are remembered already are forgotten (G-16).
   */
  @ParameterizedTest
  @EnumSource(
      names = {"REMEMBERED_COMPUTER", "REMEMBERED_COMPUTER_OF_SUPER_ADMIN", "REMEMBERED_BROWSER"})
  void aRememberedComputerCanBeSwitchedOffButNeverLastsLonger(Setting setting) {
    assertThat(setting.allows(0)).isTrue();
    assertThat(setting.allows(-1)).isFalse();
    assertThat(setting.allows(31)).isFalse();
  }

  /** 0 protects no less: the email about files that weren't accepted then leaves at once. */
  @Test
  void theQuestionAboutFilesCanLeaveAtOnce() {
    assertThat(Setting.QUESTION_EMAIL.allows(0)).isTrue();
    assertThat(Setting.QUESTION_EMAIL.allows(-1)).isFalse();
  }

  @ParameterizedTest
  @EnumSource(Setting.class)
  void isDeclaredCompletely(Setting setting) {
    assertThat(setting.allows(setting.startingValue())).isTrue();
    assertThat(setting.allows(setting.lowest() - 1)).isFalse();
    assertThat(setting.allows(setting.highest() + 1)).isFalse();
    assertThat(setting.key()).matches("[a-z][a-z.-]{2,59}");
    assertThat(setting.changedBy()).isNotNull();
    assertThat(setting.behaviour()).isNotNull();
  }

  /** The table of the product requirements says which ones. A practice never owns another one. */
  @Test
  void aPracticeOwnsExactlyThese() {
    assertThat(Setting.values())
        .filteredOn(setting -> setting.changedBy() == Setting.ChangedBy.PRACTICE_ADMIN)
        .containsExactlyInAnyOrder(
            Setting.SIGNING_CODE,
            Setting.REQUEST_TO_SIGN,
            Setting.TIME_TO_UNDO,
            Setting.UPLOAD_LINK,
            Setting.NO_USB_STICKS,
            Setting.REMINDER_INTERVAL,
            Setting.REMINDERS,
            Setting.LATEST_CHOSEN_REMINDER,
            Setting.LINK_AFTER_PAUSE,
            Setting.EMAILED_FORM,
            Setting.UPLOAD_LINK_EXTENSION,
            Setting.UPLOAD_LINK_WARNING,
            Setting.UNCONFIRMED_RECORD,
            Setting.UNCONFIRMED_WARNING,
            Setting.UNCONFIRMED_LAST_WARNING,
            Setting.INCOMPLETE_LINK,
            Setting.NOT_OPENED_CALL,
            Setting.LATEST_CALL_AGAIN);
  }

  /** Written by hand, because a wrong kind would leave something open for too long. */
  @Test
  void whatRunsAlready() {
    assertThat(Setting.values())
        .filteredOn(setting -> Running.of(setting) == Running.GIVES_ACCESS)
        .containsExactlyInAnyOrder(
            Setting.SESSION_LENGTH,
            Setting.HELP_IDLE,
            Setting.REMEMBERED_COMPUTER,
            Setting.REMEMBERED_COMPUTER_OF_SUPER_ADMIN,
            Setting.PASSKEY_CHALLENGE,
            Setting.SET_UP_LINK,
            Setting.INVITATION,
            Setting.RESET_LINK,
            Setting.RESET_CALL,
            Setting.EMAILED_CODE,
            Setting.SIGNING_CODE,
            Setting.TABLET_IDLE,
            Setting.PHONE_IDLE,
            Setting.SIGNING_LONGEST,
            Setting.LINK_IDLE,
            Setting.REMEMBERED_BROWSER,
            Setting.PAGE_CODE);
    assertThat(Setting.values())
        .filteredOn(setting -> Running.of(setting) == Running.GIVEN_DEADLINE)
        .containsExactlyInAnyOrder(
            Setting.REQUEST_TO_SIGN,
            Setting.REQUEST_TO_SEND,
            Setting.UNSIGNED_REQUEST_KEPT,
            Setting.UPLOAD_LINK,
            Setting.UNSENT_UPLOAD,
            Setting.EMAILED_FORM,
            Setting.UNCONFIRMED_RECORD,
            Setting.INCOMPLETE_LINK);
    assertThat(Setting.values())
        .filteredOn(setting -> Running.of(setting) == Running.PROTECTS)
        .containsExactly(Setting.SIGN_IN_LOCK);
    assertThat(Setting.values())
        .filteredOn(Running::canCountForOpenWork)
        .containsExactlyInAnyOrder(
            Setting.REQUEST_TO_SIGN, Setting.REQUEST_TO_SEND, Setting.UPLOAD_LINK);
  }

  /** G-16: a kind alone does nothing, so each needs a statement that shortens what runs. */
  @ParameterizedTest
  @EnumSource(Setting.class)
  void exactlyWhatGivesAccessIsShortened(Setting setting) {
    assertThat(!ShorterTimes.of(setting).isEmpty())
        .isEqualTo(Running.of(setting) == Running.GIVES_ACCESS);
  }

  @Test
  void everyGroupHasSettingsAndEverySettingAGroup() {
    assertThat(Arrays.stream(Setting.values()).map(SettingGroup::of))
        .doesNotContainNull()
        .contains(SettingGroup.values());
  }

  @Test
  void everyKeyIsDifferent() {
    assertThat(Arrays.stream(Setting.values()).map(Setting::key)).doesNotHaveDuplicates();
  }

  /** As the product requirements say it (Story 4.8). */
  @Test
  void theTimesOfReceivedFilesThatNobodyConfirms() {
    assertThat(
            List.of(
                Setting.UNCONFIRMED_RECORD,
                Setting.UNCONFIRMED_WARNING,
                Setting.UNCONFIRMED_LAST_WARNING))
        .allSatisfy(setting -> {
          assertThat(setting.type()).isEqualTo(Setting.Type.DAYS);
          assertThat(setting.changedBy()).isEqualTo(Setting.ChangedBy.PRACTICE_ADMIN);
        })
        .extracting(Setting::startingValue, Setting::lowest, Setting::highest, Setting::behaviour)
        .containsExactly(
            tuple(30, 7, 60, Setting.Behaviour.FIXED_AT_START),
            tuple(7, 1, 14, Setting.Behaviour.LIVE),
            tuple(1, 1, 14, Setting.Behaviour.LIVE));
  }
}
