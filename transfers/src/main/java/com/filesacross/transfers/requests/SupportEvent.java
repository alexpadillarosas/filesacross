package com.filesacross.transfers.requests;

/**
 * What the Super Admin sees of each kind of History entry of a Request (G-37). Whoever adds a kind
 * must decide, or this doesn't compile. The database has the same list in {@code
 * transfers.support_decision}, because what is hidden must never leave it. A test compares both.
 */
enum SupportEvent {
  SHOWN,
  /**
   * That it happened, when, and from which side. Who signed, for whom, who helped and what was
   * doubted isn't needed to find out why something is stuck.
   */
  WITHOUT_DETAILS,
  /** Not even that there is such an entry. */
  HIDDEN;

  static SupportEvent of(RequestEvent event) {
    return switch (event) {
      // It would say that there was a note.
      case NOTE_DELETED -> HIDDEN;
      case SIGNING_PACK_CHANGED,
          SIGNING_RETURNED,
          SIGNING_FINISHED,
          SIGNED_FORM_OPENED,
          SIGNED_FORM_CHANGED,
          SIGNED_FORM_COPY_SAVED,
          SIGNED_FORM_NOT_READABLE,
          SIGNER_CHECKED,
          SIGNER_CHECK_CORRECTED,
          PRIVATE_PERSON_CHECKED,
          PRIVATE_PERSON_CHECK_CHANGED,
          PRIVATE_PERSON_CHECK_WITHDRAWN,
          PRIVATE_PERSON_CHECK_ENDED,
          PRIVATE_PERSON_NOT_BELIEVED,
          FILES_CONFIRMED,
          FORM_PRINTED,
          PAPER_FORM_ATTACHED,
          PAPER_FORM_OPENED,
          PAPER_FORM_CONFIRMED ->
          WITHOUT_DETAILS;
      case SIGNING_PACK_PREPARED,
          REQUEST_STATUS_CHANGED,
          REQUEST_DEADLINE_CHANGED,
          SIGNING_CODE_SHOWN,
          SIGNING_OPENED,
          SIGNING_ENDED,
          SENDING_STARTED,
          SENDING_UNDONE,
          SENDING_STOPPED,
          SENT_EMAIL_CAME_BACK,
          SENT_EMAIL_MARKED_AS_SPAM,
          SENT_EMAIL_NEVER_LEFT,
          ENDED_EMAIL_NOT_DELIVERED,
          ADDRESS_ON_HOLD,
          ADDRESS_HOLD_ENDED,
          ADDRESS_REPLACED,
          RECIPIENT_MERGED,
          LINK_OPENED,
          BROWSER_REMEMBERED,
          LINK_OPENED_WITHOUT_CODE,
          LINK_WRONG_CODES,
          LINK_LOCKED,
          LINK_UNLOCKED,
          LINK_CODE_NEVER_LEFT,
          LINK_CODE_CAME_BACK,
          LINK_CODE_MARKED_AS_SPAM,
          RECORDS_SENT,
          UNSENT_FILES_DELETED,
          REMINDER_MADE,
          REMINDER_NEVER_LEFT,
          REMINDER_UNCLEAR,
          REMINDERS_RAN_OUT,
          ANSWER_TIME_OVER,
          FILES_REFUSED,
          FILES_LEFT_OUT,
          FILES_TAKEN_BACK,
          FILES_RETURNED,
          CHECK_DELAYED,
          REMINDERS_PAUSED,
          PAUSE_ENDED,
          REMINDER_CHOSEN,
          LINK_EXTENDED,
          SIGNING_LINK_EMAILED,
          SIGNING_LINK_RETURNED,
          FILE_NOT_THEIRS,
          SENT_FILE_REMOVED,
          LINK_END_WARNED,
          FILES_RECEIVED,
          RECEIPT_NOT_DELIVERED,
          FILE_DOWNLOADED,
          ARRIVAL_EMAIL_NOT_DELIVERED,
          RECEIVED_FILES_CONFIRMED,
          UNCONFIRMED_FILES_DELETED,
          DELETION_WARNING_NOT_DELIVERED,
          CALL_AGAIN_CHOSEN,
          PERSON_TOLD,
          MORE_FILES_ASKED ->
          SHOWN;
    };
  }
}
