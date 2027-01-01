package com.filesacross.core.access;

import com.filesacross.core.gate.GrantPurpose;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.settings.Setting;

/**
 * What depends on the purpose of a grant that a visitor opens after one question.
 *
 * @param code how long the code or the link can be used
 * @param codesPerDay how many of them for one subject
 * @param wrongAnswers to the question that comes first
 * @param idle how long the session lasts without activity
 * @param longest how long it lasts at most
 * @param warning how long before its end the visitor is warned
 * @param made what the History says of a new code or link
 * @param confirmed of the right answer
 * @param ended of the end, unless the visitor answered
 */
record GrantRules(
    Setting code,
    Setting codesPerDay,
    Setting wrongAnswers,
    Setting idle,
    Setting longest,
    Setting warning,
    HistoryEvent made,
    HistoryEvent confirmed,
    HistoryEvent ended) {

  private static final GrantRules SIGN_ON_TABLET = signing(Setting.TABLET_IDLE);
  private static final GrantRules SIGN_ON_PHONE = signing(Setting.PHONE_IDLE);

  /** Whoever has the link opens the form on a device of their own, as with a phone. */
  private static final GrantRules SIGN_BY_EMAIL =
      new GrantRules(
          Setting.EMAILED_FORM,
          Setting.FORM_EMAILS_PER_DAY,
          Setting.WRONG_SIGNING_ANSWERS,
          Setting.PHONE_IDLE,
          Setting.SIGNING_LONGEST,
          Setting.SIGNING_WARNING,
          HistoryEvent.SIGNING_LINK_EMAILED,
          HistoryEvent.SIGNING_OPENED,
          HistoryEvent.SIGNING_ENDED);

  /** The devices differ in nothing else (AD-2). */
  private static GrantRules signing(Setting idle) {
    return new GrantRules(
        Setting.SIGNING_CODE,
        Setting.SIGNING_CODES_PER_DAY,
        Setting.WRONG_SIGNING_ANSWERS,
        idle,
        Setting.SIGNING_LONGEST,
        Setting.SIGNING_WARNING,
        HistoryEvent.SIGNING_CODE_SHOWN,
        HistoryEvent.SIGNING_OPENED,
        HistoryEvent.SIGNING_ENDED);
  }

  static GrantRules of(GrantPurpose purpose) {
    return switch (purpose) {
      case SIGN_ON_TABLET -> SIGN_ON_TABLET;
      case SIGN_ON_PHONE -> SIGN_ON_PHONE;
      case SIGN_BY_EMAIL -> SIGN_BY_EMAIL;
      case UPLOAD -> throw new IllegalArgumentException("UploadLinks has the rules of " + purpose);
    };
  }
}
