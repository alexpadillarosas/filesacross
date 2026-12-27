package com.filesacross.transfers.requests;

/**
 * Those of {@link com.filesacross.core.history.HistoryEvent} that can be about a Request or its
 * SigningPack, with the same names. The staff app has a sentence for each, and a test finds one
 * that is missing here or there.
 */
public enum RequestEvent {
  SIGNING_PACK_PREPARED,
  SIGNING_PACK_CHANGED,
  REQUEST_STATUS_CHANGED,
  SIGNING_CODE_SHOWN,
  SIGNING_OPENED,
  SIGNING_RETURNED,
  SIGNING_ENDED,
  SIGNING_FINISHED,
  SIGNED_FORM_OPENED,
  SIGNED_FORM_CHANGED,
  SIGNER_CHECKED,
  SIGNER_CHECK_CORRECTED,
  PRIVATE_PERSON_CHECKED,
  PRIVATE_PERSON_CHECK_CHANGED,
  PRIVATE_PERSON_CHECK_WITHDRAWN,
  PRIVATE_PERSON_CHECK_ENDED,
  PRIVATE_PERSON_NOT_BELIEVED,
  SENDING_STARTED,
  SENDING_UNDONE,
  SENDING_STOPPED,
  SENT_EMAIL_CAME_BACK,
  SENT_EMAIL_MARKED_AS_SPAM,
  SENT_EMAIL_NEVER_LEFT;

  /** Whether it says on which device. */
  boolean isOnADevice() {
    return switch (this) {
      case SIGNING_CODE_SHOWN, SIGNING_OPENED, SIGNING_RETURNED, SIGNING_ENDED, SIGNING_FINISHED ->
          true;
      case SIGNING_PACK_PREPARED,
          SIGNING_PACK_CHANGED,
          REQUEST_STATUS_CHANGED,
          SIGNED_FORM_OPENED,
          SIGNED_FORM_CHANGED,
          SIGNER_CHECKED,
          SIGNER_CHECK_CORRECTED,
          PRIVATE_PERSON_CHECKED,
          PRIVATE_PERSON_CHECK_CHANGED,
          PRIVATE_PERSON_CHECK_WITHDRAWN,
          PRIVATE_PERSON_CHECK_ENDED,
          PRIVATE_PERSON_NOT_BELIEVED,
          SENDING_STARTED,
          SENDING_UNDONE,
          SENDING_STOPPED,
          SENT_EMAIL_CAME_BACK,
          SENT_EMAIL_MARKED_AS_SPAM,
          SENT_EMAIL_NEVER_LEFT ->
          false;
    };
  }
}
