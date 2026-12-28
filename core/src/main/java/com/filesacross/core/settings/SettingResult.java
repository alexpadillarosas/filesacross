package com.filesacross.core.settings;

import java.time.Instant;

/** What came of a change of a setting. Only {@link Saved} changed anything. */
public sealed interface SettingResult {

  /**
   * Also when the same was saved before, and nothing changed now.
   *
   * @param isFinished whether it counts everywhere already
   */
  record Saved(ShownSetting now, boolean isFinished) implements SettingResult {}

  /**
   * Nothing that whoever asks can change: a setting of the Super Admin for a practice, or a choice
   * about open work where there is none.
   */
  record NotPossible() implements SettingResult {}

  record OutOfRange(int lowest, int highest) implements SettingResult {}

  /**
   * It makes no sense together with another setting.
   *
   * @param otherValue what counts for that one now
   * @param lowest that fits it
   * @param highest that fits it
   */
  record Contradicts(Setting other, int otherValue, int lowest, int highest)
      implements SettingResult {}

  /** Somebody else, or another window, changed it since the page was loaded. */
  record ChangedMeanwhile() implements SettingResult {}

  /**
   * @param nextAt when the practice can change a setting again
   */
  record Limit(Instant nextAt) implements SettingResult {}
}
