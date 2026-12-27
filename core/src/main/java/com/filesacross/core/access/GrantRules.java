package com.filesacross.core.access;

import com.filesacross.core.gate.GrantPurpose;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.settings.Setting;

/**
 * What depends on the purpose of a grant that a code on a screen opens.
 *
 * @param code how long the code can be used
 * @param codesPerDay for one subject
 * @param wrongAnswers to the question that comes first
 * @param idle how long the session lasts without activity
 * @param longest how long it lasts at most
 * @param warning how long before its end the visitor is warned
 * @param shown what the History says of a new code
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
    HistoryEvent shown,
    HistoryEvent confirmed,
    HistoryEvent ended) {

  private static final GrantRules SIGN_ON_TABLET = signing(Setting.TABLET_IDLE);
  private static final GrantRules SIGN_ON_PHONE = signing(Setting.PHONE_IDLE);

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
      case UPLOAD -> throw new IllegalArgumentException("UploadLinks has the rules of " + purpose);
    };
  }
}
