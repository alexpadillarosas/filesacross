package com.filesacross.transfers.requests;

import com.filesacross.core.access.Grants.EndReason;
import java.time.Instant;

/**
 * What Staff must know about the newest link to a form that was emailed. The page of the form and
 * the list of what needs Staff both read it here.
 *
 * @param isLocked after too many wrong dates of birth
 * @param endsSoon whether it still works, but only for a short time
 * @param problem what went wrong with the email, or null when nothing is known, or when it doesn't
 *     matter any more
 */
record FormNews(boolean isLocked, boolean endsSoon, FormEmailProblem problem) {

  /** Of a form that was never emailed. */
  static final FormNews NONE = new FormNews(false, false, null);

  /**
   * @param ended why the link ended, or null
   * @param canBeSigned whether the link would open the form
   */
  static FormNews of(
      EndReason ended,
      boolean isOpened,
      FormEmailProblem problem,
      boolean canBeSigned,
      FormLinkTime time,
      Instant now) {
    // Whoever opened the link has the email. Only that they don't want it still matters then.
    var isOld = isOpened && problem != FormEmailProblem.COMPLAINT;
    return new FormNews(
        ended == EndReason.WRONG_ANSWERS,
        ended == null && canBeSigned && time.endsSoon(now),
        ended == EndReason.SIGNED || isOld ? null : problem);
  }
}
