package com.filesacross.core.settings;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** G-34. */
class ContradictionsTest {

  /** Each pair at the last value that fits and the first that doesn't, from both sides. */
  @ParameterizedTest
  @CsvSource({
    "SIGNING_WARNING, 1, TABLET_IDLE, 2, true",
    "SIGNING_WARNING, 2, TABLET_IDLE, 4, true",
    "SIGNING_WARNING, 2, TABLET_IDLE, 3, false",
    "SIGNING_WARNING, 5, TABLET_IDLE, 10, true",
    "SIGNING_WARNING, 5, TABLET_IDLE, 9, false",
    "LINK_WARNING, 5, LINK_IDLE, 10, true",
    "LINK_WARNING, 5, LINK_IDLE, 9, false",
    "WRONG_EMAILED_CODE_TRIES, 5, WRONG_LINK_CODES_BY_NETWORK, 5, true",
    "WRONG_EMAILED_CODE_TRIES, 5, WRONG_LINK_CODES_BY_NETWORK, 4, false",
    "WRONG_EMAILED_CODE_TRIES, 5, WRONG_LINK_CODES_UNTIL_LOCK, 5, true",
    "WRONG_EMAILED_CODE_TRIES, 5, WRONG_LINK_CODES_UNTIL_LOCK, 4, false",
    "PHONE_IDLE, 30, SIGNING_LONGEST, 30, true",
    "PHONE_IDLE, 31, SIGNING_LONGEST, 30, false",
    "REQUEST_WARNING, 27, REQUEST_TO_SEND, 1, true",
    "REQUEST_WARNING, 28, REQUEST_TO_SEND, 1, false",
    "REQUEST_WARNING, 30, REQUEST_TO_SEND, 2, true",
    "CHANGE_REMINDER, 1, CHANGE_TIME_OUT, 2, true",
    "CHANGE_REMINDER, 2, CHANGE_TIME_OUT, 2, false",
    "RESET_LINKS_PER_PERSON, 10, RESET_LINKS_PER_PRACTICE, 10, true",
    "RESET_LINKS_PER_PERSON, 11, RESET_LINKS_PER_PRACTICE, 10, false",
    "UPLOAD_SIZE, 500, UPLOAD_SIZE_PER_DAY, 500, true",
    "UPLOAD_SIZE, 501, UPLOAD_SIZE_PER_DAY, 500, false",
    "UPLOAD_FILES, 50, UPLOADS_PER_DAY, 50, true",
    "UPLOAD_FILES, 51, UPLOADS_PER_DAY, 50, false",
    "PAGE_CODES_PER_NETWORK, 40, PAGE_CODES_PER_WIDE_NETWORK, 40, true",
    "PAGE_CODES_PER_NETWORK, 41, PAGE_CODES_PER_WIDE_NETWORK, 40, false",
    "PAGE_CODES_PER_WIDE_NETWORK, 100, PAGE_CODES_OF_ALL, 100, true",
    "PAGE_CODES_PER_WIDE_NETWORK, 101, PAGE_CODES_OF_ALL, 100, false",
    "PAGE_CODES_PER_PAGE, 100, PAGE_CODES_OF_ALL, 100, true",
    "PAGE_CODES_PER_PAGE, 101, PAGE_CODES_OF_ALL, 100, false",
    "PAGE_CODES_PER_ADDRESS, 3, PAGE_CODES_PER_ADDRESS_PER_DAY, 3, true",
    "PAGE_CODES_PER_ADDRESS, 4, PAGE_CODES_PER_ADDRESS_PER_DAY, 3, false",
    "WRONG_PAGE_CODES_BY_NETWORK, 20, WRONG_PAGE_CODES_BY_WIDE_NETWORK, 20, true",
    "WRONG_PAGE_CODES_BY_NETWORK, 21, WRONG_PAGE_CODES_BY_WIDE_NETWORK, 20, false",
    "PAGE_CODE, 15, PHONE_IDLE, 15, true",
    "PAGE_CODE, 16, PHONE_IDLE, 15, false"
  })
  void onlyWhatMakesSenseFits(Setting one, int value, Setting other, int otherValue, boolean fits) {
    assertThat(Contradictions.fit(one, value, other, otherValue)).isEqualTo(fits);
    assertThat(Contradictions.fit(other, otherValue, one, value)).isEqualTo(fits);
    assertThat(Contradictions.partnersOf(one)).contains(other);
    assertThat(Contradictions.partnersOf(other)).contains(one);
  }

  /** So nobody is stuck, and a system that nobody changed is in order. */
  @ParameterizedTest
  @EnumSource(Setting.class)
  void thereIsAlwaysAValueThatFitsAndTheStartingValuesDo(Setting setting) {
    for (var other : Contradictions.partnersOf(setting)) {
      assertThat(setting.changedBy()).isEqualTo(Setting.ChangedBy.SUPER_ADMIN);
      assertThat(other.changedBy()).isEqualTo(Setting.ChangedBy.SUPER_ADMIN);
      assertThat(Contradictions.fit(setting, setting.startingValue(), other, other.startingValue()))
          .isTrue();
      for (var value = other.lowest(); value <= other.highest(); value++) {
        var fitting = Contradictions.fitting(setting, other, value);
        assertThat(fitting).isNotEmpty();
        // Without a hole, so that the page can name the lowest and the highest.
        assertThat(fitting[fitting.length - 1] - fitting[0] + 1).isEqualTo(fitting.length);
      }
    }
  }

  @Test
  void mostSettingsHaveNoPartner() {
    assertThat(Arrays.stream(Setting.values()))
        .filteredOn(setting -> !Contradictions.partnersOf(setting).isEmpty())
        .hasSize(28);
  }
}
