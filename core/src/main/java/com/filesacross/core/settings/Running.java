package com.filesacross.core.settings;

/**
 * What a new value of a setting does with what runs already. Whoever adds a setting must say it, or
 * it doesn't compile.
 */
public enum Running {
  /**
   * It gives somebody access until its end. A shorter time counts at once for all of them, and a
   * longer one only for new ones: see {@link ShorterTimes}.
   */
  GIVES_ACCESS,
  /** Its end was given to somebody, so it stays, unless the person chooses otherwise. */
  GIVEN_DEADLINE,
  /** Nothing keeps the old value. */
  NOTHING,
  /** It protects, so what runs already isn't cut short by a shorter time. */
  PROTECTS;

  public static Running of(Setting setting) {
    return switch (setting) {
      case SESSION_LENGTH,
          REMEMBERED_COMPUTER,
          REMEMBERED_COMPUTER_OF_SUPER_ADMIN,
          PASSKEY_CHALLENGE,
          SET_UP_LINK,
          INVITATION,
          RESET_LINK,
          RESET_CALL,
          HELP_IDLE,
          EMAILED_CODE,
          SIGNING_CODE,
          TABLET_IDLE,
          PHONE_IDLE,
          SIGNING_LONGEST,
          LINK_IDLE,
          REMEMBERED_BROWSER,
          PAGE_CODE ->
          GIVES_ACCESS;
      case REQUEST_TO_SIGN,
          REQUEST_TO_SEND,
          UNSIGNED_REQUEST_KEPT,
          UPLOAD_LINK,
          UNSENT_UPLOAD,
          EMAILED_FORM,
          UNCONFIRMED_RECORD,
          INCOMPLETE_LINK,
          WRONG_PATIENT_KEPT ->
          GIVEN_DEADLINE;
      case SIGN_IN_LOCK -> PROTECTS;
      case WRONG_SIGN_IN_TRIES,
          WRONG_SIGN_IN_TRIES_PER_ADDRESS,
          SESSION_WARNING,
          RECOVERY_CODES,
          PASSWORD_CHANGES_PER_DAY,
          INVITATION_EMAILS_PER_DAY,
          RESET_LINKS_PER_PERSON,
          RESET_LINKS_PER_PRACTICE,
          EMAILED_CODES_PER_HOUR,
          WRONG_EMAILED_CODE_TRIES,
          WRONG_LINK_CODES_BY_NETWORK,
          WRONG_LINK_CODES_UNTIL_LOCK,
          // Its end is never stored, so also a block that runs already follows a new value.
          LINK_CODE_BLOCK,
          LINK_WARNING,
          SIGNING_CODES_PER_DAY,
          WRONG_SIGNING_ANSWERS,
          SIGNING_WARNING,
          RECIPIENTS_PER_FORM,
          NEW_REQUESTS_PER_DAY,
          REQUEST_OPENINGS_PER_DAY,
          REQUEST_WARNING,
          SUSPENSION_REMINDER,
          TIME_TO_UNDO,
          SENDINGS_PER_DAY,
          SENT_PER_DAY,
          SHARED_ENTRIES_PER_DAY,
          SHARED_ENTRY_CALLS_PER_DAY,
          UNFINISHED_FILES,
          WHO_MAY_CONFIRM,
          NO_USB_STICKS,
          OPEN_LIST_REFRESH,
          NOTES_PER_DAY,
          // A proposal keeps both of its moments.
          CHANGE_REMINDER,
          CHANGE_TIME_OUT,
          UPLOAD_SIZE,
          UPLOAD_FILES,
          UPLOAD_SIZE_PER_DAY,
          UPLOADS_PER_DAY,
          PAPER_SIZE,
          PAPER_SCANS_PER_DAY,
          ACCEPT_PDF,
          ACCEPT_PNG,
          ACCEPT_JPG,
          ACCEPT_TIFF,
          ACCEPT_XML,
          ACCEPT_ZIP,
          // When the next one is due is never stored.
          REMINDER_INTERVAL,
          REMINDERS,
          REMINDER_HOUR,
          REMINDERS_PER_MORNING,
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
          LATEST_CHOSEN_REMINDER,
          LINK_AFTER_PAUSE,
          LONGEST_LINK,
          DATE_CHANGES_PER_DAY,
          FORM_EMAILS_PER_DAY,
          FORM_EMAILS_PER_PRACTICE,
          SEARCHED_PAGES,
          SEARCHED_LETTERS,
          UPLOAD_LINK_EXTENSION,
          UPLOAD_LINK_WARNING,
          PAGE_SEARCHES_PER_BROWSER,
          PAGE_SEARCHES_PER_NETWORK,
          PAGE_SEARCHES_PER_WIDE_NETWORK,
          DOWNLOADS_PER_DAY,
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
          // As the block for links, its end is never stored.
          PAGE_CODE_BLOCK,
          UNCONFIRMED_WARNING,
          UNCONFIRMED_LAST_WARNING,
          NOT_OPENED_CALL,
          LATEST_CALL_AGAIN,
          PROBLEM_MESSAGES_PER_DAY ->
          NOTHING;
    };
  }

  /**
   * Whether a person can choose that a new value counts for what is open, too. When something that
   * is closed is deleted stays as it was said.
   */
  public static boolean canCountForOpenWork(Setting setting) {
    return setting == Setting.REQUEST_TO_SIGN
        || setting == Setting.REQUEST_TO_SEND
        || setting == Setting.UPLOAD_LINK;
  }
}
