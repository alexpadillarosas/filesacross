package com.filesacross.transfers.requests;

import com.filesacross.core.email.EmailReports;
import java.util.Optional;

/**
 * What went wrong with an email that brought a form to sign. The names are stored. Later ones say
 * more, and replace earlier ones.
 */
public enum FormEmailProblem {
  /** It never left. */
  FAILED,
  /** A try was made, and nobody will ever know what came of it. */
  UNCLEAR,
  /** It never left, and the day that it names is over. Another one names another day. */
  TOO_LATE,
  /** It never left, because an earlier one was marked as spam there. */
  MARKED_BEFORE,
  /** The provider accepted it, and never tried to deliver it. */
  NOT_TRIED,
  RETURNED,
  NO_MAILBOX,
  /** Marked as spam. The practice sends no form to this address any more. */
  COMPLAINT;

  /** Nothing when the report is no problem. */
  static Optional<FormEmailProblem> of(EmailReports.Kind kind) {
    return switch (kind) {
      case DELAYED, DELIVERED -> Optional.empty();
      case NOT_TRIED -> Optional.of(NOT_TRIED);
      case RETURNED -> Optional.of(RETURNED);
      case NO_MAILBOX -> Optional.of(NO_MAILBOX);
      case COMPLAINT -> Optional.of(COMPLAINT);
    };
  }
}
