package com.filesacross.core.settings;

/** Where a setting stands on the screen. A new one without a group doesn't compile. */
public enum SettingGroup {
  SIGNING_IN,
  ACCOUNTS,
  EMAILED_CODES,
  SIGNING,
  REQUESTS,
  SENDING,
  LINKS,
  OLD_PRACTICES,
  UPLOADS,
  PUBLIC_PAGES;

  public static SettingGroup of(Setting setting) {
    return switch (setting) {
      case WRONG_SIGN_IN_TRIES,
          WRONG_SIGN_IN_TRIES_PER_ADDRESS,
          SIGN_IN_LOCK,
          SESSION_LENGTH,
          SESSION_WARNING,
          REMEMBERED_COMPUTER,
          REMEMBERED_COMPUTER_OF_SUPER_ADMIN,
          RECOVERY_CODES,
          PASSWORD_CHANGES_PER_DAY,
          PASSKEY_CHALLENGE ->
          SIGNING_IN;
      case SET_UP_LINK,
          INVITATION,
          INVITATION_EMAILS_PER_DAY,
          RESET_LINK,
          RESET_CALL,
          HELP_IDLE,
          SUSPENSION_REMINDER,
          RESET_LINKS_PER_PERSON,
          RESET_LINKS_PER_PRACTICE ->
          ACCOUNTS;
      case EMAILED_CODE, EMAILED_CODES_PER_HOUR, WRONG_EMAILED_CODE_TRIES -> EMAILED_CODES;
      case SIGNING_CODE,
          SIGNING_CODES_PER_DAY,
          WRONG_SIGNING_ANSWERS,
          TABLET_IDLE,
          PHONE_IDLE,
          SIGNING_LONGEST,
          SIGNING_WARNING,
          EMAILED_FORM,
          FORM_EMAILS_PER_DAY,
          FORM_EMAILS_PER_PRACTICE,
          PAPER_SIZE,
          PAPER_SCANS_PER_DAY ->
          SIGNING;
      case RECIPIENTS_PER_FORM,
          NEW_REQUESTS_PER_DAY,
          REQUEST_OPENINGS_PER_DAY,
          REQUEST_TO_SIGN,
          REQUEST_TO_SEND,
          REQUEST_WARNING,
          UNSIGNED_REQUEST_KEPT,
          OPEN_LIST_REFRESH,
          NOTES_PER_DAY,
          DOWNLOADS_PER_DAY,
          UNCONFIRMED_RECORD,
          UNCONFIRMED_WARNING,
          UNCONFIRMED_LAST_WARNING,
          WRONG_PATIENT_KEPT ->
          REQUESTS;
      case TIME_TO_UNDO,
          SENDINGS_PER_DAY,
          SENT_PER_DAY,
          UPLOAD_LINK,
          NO_USB_STICKS,
          REMINDER_INTERVAL,
          REMINDERS,
          REMINDER_HOUR,
          REMINDERS_PER_MORNING,
          LATEST_CHOSEN_REMINDER,
          LINK_AFTER_PAUSE,
          LONGEST_LINK,
          DATE_CHANGES_PER_DAY,
          UPLOAD_LINK_EXTENSION,
          UPLOAD_LINK_WARNING,
          INCOMPLETE_LINK,
          NOT_OPENED_CALL,
          LATEST_CALL_AGAIN,
          PROBLEM_MESSAGES_PER_DAY ->
          SENDING;
      case WRONG_LINK_CODES_BY_NETWORK,
          LINK_CODE_BLOCK,
          WRONG_LINK_CODES_UNTIL_LOCK,
          LINK_IDLE,
          LINK_WARNING,
          REMEMBERED_BROWSER ->
          LINKS;
      case SHARED_ENTRIES_PER_DAY,
          SHARED_ENTRY_CALLS_PER_DAY,
          UNFINISHED_FILES,
          WHO_MAY_CONFIRM,
          CHANGE_REMINDER,
          CHANGE_TIME_OUT,
          PAGE_SEARCHES_PER_BROWSER,
          PAGE_SEARCHES_PER_NETWORK,
          PAGE_SEARCHES_PER_WIDE_NETWORK ->
          OLD_PRACTICES;
      case UPLOAD_SIZE,
          UPLOAD_FILES,
          UPLOAD_SIZE_PER_DAY,
          UPLOADS_PER_DAY,
          UNSENT_UPLOAD,
          ACCEPT_PDF,
          ACCEPT_PNG,
          ACCEPT_JPG,
          ACCEPT_TIFF,
          ACCEPT_XML,
          ACCEPT_ZIP,
          SCAN_LATE,
          SCAN_TRIES,
          UNPACKED_SIZE,
          UNPACKED_FILES,
          UNPACKED_LEVELS,
          CHECK_TIME,
          CHECK_DELAY_TOLD,
          LONGEST_CHECK,
          QUESTION_EMAIL,
          QUESTION_UNANSWERED,
          SEARCHED_PAGES,
          SEARCHED_LETTERS ->
          UPLOADS;
      case PAGE_CODE,
          PAGE_CODES_PER_BROWSER,
          PAGE_CODES_PER_NETWORK,
          PAGE_CODES_PER_WIDE_NETWORK,
          PAGE_CODES_PER_PAGE,
          PAGE_CODES_OF_ALL,
          PAGE_CODES_PER_ADDRESS,
          PAGE_CODES_PER_ADDRESS_PER_DAY,
          WRONG_PAGE_CODES,
          WRONG_PAGE_CODES_BY_NETWORK,
          WRONG_PAGE_CODES_BY_WIDE_NETWORK,
          PAGE_CODE_BLOCK ->
          PUBLIC_PAGES;
    };
  }
}
