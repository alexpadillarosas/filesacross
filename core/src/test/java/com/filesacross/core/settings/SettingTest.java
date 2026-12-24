package com.filesacross.core.settings;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class SettingTest {

  @Test
  void theNumbersOfTheProductRequirements() {
    assertRange(Setting.WRONG_SIGN_IN_TRIES, 5, 3, 10);
    assertRange(Setting.SIGN_IN_LOCK, 15, 5, 60);
    assertRange(Setting.SESSION_LENGTH, 8, 1, 12);
    assertThat(Setting.SIGN_IN_LOCK.type()).isEqualTo(Setting.Type.MINUTES);
    assertThat(Setting.SESSION_LENGTH.type()).isEqualTo(Setting.Type.HOURS);
  }

  private static void assertRange(Setting setting, int start, int lowest, int highest) {
    assertThat(setting.startingValue()).isEqualTo(start);
    assertThat(setting.lowest()).isEqualTo(lowest);
    assertThat(setting.highest()).isEqualTo(highest);
  }

  /** Q-18: no value of any setting means "off". */
  @ParameterizedTest
  @EnumSource(Setting.class)
  void noneCanSwitchAProtectionOff(Setting setting) {
    assertThat(setting.lowest()).isPositive();
    assertThat(setting.allows(0)).isFalse();
    assertThat(setting.allows(-1)).isFalse();
    assertThat(setting.allows(Integer.MAX_VALUE)).isFalse();
  }

  @ParameterizedTest
  @EnumSource(Setting.class)
  void isDeclaredCompletely(Setting setting) {
    assertThat(setting.allows(setting.startingValue())).isTrue();
    assertThat(setting.allows(setting.lowest() - 1)).isFalse();
    assertThat(setting.allows(setting.highest() + 1)).isFalse();
    assertThat(setting.key()).matches("[a-z][a-z.-]{2,59}");
    assertThat(setting.changedBy()).isNotNull();
    assertThat(setting.behaviour()).isNotNull();
  }

  @Test
  void everyKeyIsDifferent() {
    assertThat(Arrays.stream(Setting.values()).map(Setting::key)).doesNotHaveDuplicates();
  }
}
