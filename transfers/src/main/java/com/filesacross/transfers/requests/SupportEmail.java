package com.filesacross.transfers.requests;

import com.filesacross.core.email.Template;
import java.util.Optional;

/**
 * The emails about a Request, as the Super Admin sees them: which one it was, and never to whom or
 * with which words. The names are those of {@link Template}.
 */
public enum SupportEmail {
  REQUEST,
  REQUEST_REMINDER,
  REQUEST_ENDED,
  REQUEST_ENDS_SOON,
  LINK_ENDS_SOON,
  REQUEST_ANSWERED,
  FILES_NEED_ANSWER,
  FILES_NOT_ACCEPTED,
  FILES_DELETED,
  FILES_GONE,
  CHECK_DELAYED,
  CHECK_DELAYED_FOR_PRACTICE,
  SENDING_RECEIPT,
  SENDING_RECEIPT_INCOMPLETE,
  UPLOAD_CODE,
  FORM_TO_SIGN,
  PAGE_FORM_SIGNED,
  RECORD_ARRIVED,
  DELIVERY_RECEIPT,
  DELIVERY_RECEIPT_COPY,
  FILES_DELETED_SOON;

  /**
   * Nothing for one that is never about a Request. Whoever adds an email must decide, or this
   * doesn't compile. The database has a decision for each too: {@code transfers.support_statuses}.
   */
  static Optional<SupportEmail> of(Template template) {
    return Optional.ofNullable(
        switch (template) {
          case REQUEST -> REQUEST;
          case REQUEST_REMINDER -> REQUEST_REMINDER;
          case REQUEST_ENDED -> REQUEST_ENDED;
          case REQUEST_ENDS_SOON -> REQUEST_ENDS_SOON;
          case LINK_ENDS_SOON -> LINK_ENDS_SOON;
          case REQUEST_ANSWERED -> REQUEST_ANSWERED;
          case FILES_NEED_ANSWER -> FILES_NEED_ANSWER;
          case FILES_NOT_ACCEPTED -> FILES_NOT_ACCEPTED;
          case FILES_DELETED -> FILES_DELETED;
          case FILES_GONE -> FILES_GONE;
          case CHECK_DELAYED -> CHECK_DELAYED;
          case CHECK_DELAYED_FOR_PRACTICE -> CHECK_DELAYED_FOR_PRACTICE;
          case SENDING_RECEIPT -> SENDING_RECEIPT;
          case SENDING_RECEIPT_INCOMPLETE -> SENDING_RECEIPT_INCOMPLETE;
          case UPLOAD_CODE -> UPLOAD_CODE;
          case FORM_TO_SIGN -> FORM_TO_SIGN;
          case PAGE_FORM_SIGNED -> PAGE_FORM_SIGNED;
          case RECORD_ARRIVED -> RECORD_ARRIVED;
          case DELIVERY_RECEIPT -> DELIVERY_RECEIPT;
          case DELIVERY_RECEIPT_COPY -> DELIVERY_RECEIPT_COPY;
          case FILES_DELETED_SOON -> FILES_DELETED_SOON;
          case INVITATION,
              REPLY_INBOX_CODE,
              PRACTICE_CHANGED,
              PRACTICE_STILL_SUSPENDED,
              FILE_CHANGED,
              SCANS_LATE,
              CHANGE_WAITS,
              CHANGE_WAITS_FOR_SUPER_ADMIN,
              ADDRESS_REPLACED,
              SIGN_IN_RESET,
              COLLEAGUE_RESET,
              SUPER_ADMIN_RESET,
              PASSWORD_CHANGED,
              PASSKEY_ADDED,
              PASSKEY_REMOVED,
              PASSKEYS_COMPLETE,
              PASSKEY_COPIED,
              PAGE_CODE ->
              null;
        });
  }
}
