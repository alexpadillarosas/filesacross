package com.filesacross.transfers.requests;

import com.filesacross.core.email.EmailState;
import java.util.Arrays;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * What a Patient, or whoever signed, hears of at all, and whether it is still true (FR-24). For an
 * email before it leaves and for a call before it is shown, this is the one rule. {@link #SQL} is
 * made from it, and a test compares both for every status and reason.
 */
final class PatientNews {

  private PatientNews() {}

  /**
   * Without a default, so that a new status or reason doesn't compile before somebody decides.
   *
   * @param reason for closing it, or null
   * @return null when it is nothing
   */
  static PatientMessage dueFor(Status to, ClosedReason reason) {
    return switch (to) {
      case SENT -> PatientMessage.SENT;
      case COMPLETE -> PatientMessage.ARRIVED;
      case REFUSED -> PatientMessage.PROBLEM;
      case CLOSED ->
          switch (reason) {
            case EXPIRED, NOT_SENT_IN_TIME, CLOSED_BY_STAFF -> PatientMessage.PROBLEM;
            case WITHDRAWN -> PatientMessage.WITHDRAWN;
            case NOT_SIGNED, NOT_OUR_PATIENT -> null;
          };
      case WAITING_FOR_SIGNATURE,
          NEW_FROM_WEBSITE,
          READY_TO_SEND,
          OPENED,
          CANNOT_UPLOAD,
          BEING_CHECKED,
          RECEIVED,
          NOT_COLLECTED ->
          null;
    };
  }

  /**
   * Whether it can be true, now or as soon as the email with the Request has left.
   *
   * @param status null when only a later release knows it
   * @param reason why it is closed, or null. As above
   */
  static boolean canBeTrue(PatientMessage message, Status status, ClosedReason reason) {
    return switch (message) {
      case ARRIVED, WITHDRAWN -> true;
      case PROBLEM ->
          status == Status.REFUSED
              || status == Status.CLOSED
                  && reason != null
                  && dueFor(status, reason) == PatientMessage.PROBLEM;
      case SENT -> status == Status.SENT || status != null && isOnItsWay(status);
    };
  }

  /** Whoever opened or answered it has it, whatever the outbox knows. */
  private static boolean isOnItsWay(Status status) {
    return switch (status) {
      case OPENED, CANNOT_UPLOAD, BEING_CHECKED, RECEIVED, NOT_COLLECTED -> true;
      case WAITING_FOR_SIGNATURE,
          NEW_FROM_WEBSITE,
          READY_TO_SEND,
          SENT,
          REFUSED,
          COMPLETE,
          CLOSED ->
          false;
    };
  }

  /**
   * @param request what became of the newest email with the Request, or null when there is none
   */
  static boolean isTrue(
      PatientMessage message, Status status, ClosedReason reason, EmailState request) {
    return canBeTrue(message, status, reason)
        && (message != PatientMessage.SENT
            || status != Status.SENT
            || request != null && hasLeft(request));
  }

  /** One that came back told the Old Practice nothing, so the Patient waits too. */
  private static boolean hasLeft(EmailState state) {
    return switch (state) {
      case SENT, DELIVERED, DELAYED, COMPLAINT -> true;
      case NOT_SENT, TRYING_AGAIN, NOT_TRIED, RETURNED, NO_MAILBOX, FAILED -> false;
    };
  }

  /** SQL: whether what the call "c" is about is true of its Request "r". */
  static final String SQL =
      """
      (CASE c.about
        WHEN 'SENT' THEN r.status IN (%s) OR r.status = 'SENT' AND coalesce((SELECT %s
          FROM core.email e WHERE e.about_id = r.id AND e.template = 'REQUEST'
          ORDER BY e.id DESC LIMIT 1), 'FAILED') IN (%s)
        WHEN 'PROBLEM' THEN r.status = 'REFUSED'
          OR r.status = 'CLOSED' AND coalesce(r.closed_reason, '') IN (%s)
        ELSE true END)\
      """
          .formatted(
              names(Status.values(), PatientNews::isOnItsWay),
              EmailState.SQL,
              names(EmailState.values(), PatientNews::hasLeft),
              names(
                  ClosedReason.values(),
                  reason -> canBeTrue(PatientMessage.PROBLEM, Status.CLOSED, reason)));

  private static <T extends Enum<T>> String names(T[] all, Predicate<T> wanted) {
    return Arrays.stream(all)
        .filter(wanted)
        .map(one -> "'" + one.name() + "'")
        .collect(Collectors.joining(", "));
  }
}
