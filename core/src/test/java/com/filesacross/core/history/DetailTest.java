package com.filesacross.core.history;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.gate.Role;
import java.util.List;
import org.junit.jupiter.api.Test;

class DetailTest {

  @Test
  void holdsOnlyFixedWordsAndNumbers() {
    assertThat(Detail.asJson(List.of())).isEqualTo("{}");
    assertThat(
            Detail.asJson(
                List.of(
                    Detail.of(Detail.Name.REASON, HistoryEvent.SIGNED_IN),
                    Detail.of(Detail.Name.MINUTES, 15))))
        .isEqualTo("{\"REASON\":\"SIGNED_IN\",\"MINUTES\":15}");
  }

  @Test
  void holdsTheOldAndTheNewRole() {
    assertThat(Detail.asJson(List.of(Detail.changed(Role.PRACTICE_ADMIN, Role.STAFF))))
        .isEqualTo("{\"ROLE\":{\"OLD\":\"PRACTICE_ADMIN\",\"NEW\":\"STAFF\"}}");
  }

  @Test
  void holdsTheOldAndTheNewStatusAndWhichPartsChanged() {
    assertThat(
            Detail.asJson(
                List.of(
                    Detail.changed(Detail.Name.STATUS, null, Role.STAFF),
                    Detail.of(Detail.Name.CHANGED, List.of(Role.STAFF, Role.SUPER_ADMIN)))))
        .isEqualTo(
            "{\"STATUS\":{\"OLD\":null,\"NEW\":\"STAFF\"},\"CHANGED\":[\"STAFF\",\"SUPER_ADMIN\"]}");
  }

  @Test
  void holdsTheOldAndTheNewValueOfAPractice() {
    assertThat(
            Detail.asJson(
                List.of(
                    Detail.changed(Detail.OfPractice.PHONE, null, "0255501234"),
                    Detail.changed(Detail.OfPractice.NAME, "The \"Old\" \\ One", "Line\nbreak"),
                    Detail.changed(Detail.OfPractice.COLOUR, "#5b3cc4", null))))
        .isEqualTo(
            "{\"PHONE\":{\"OLD\":null,\"NEW\":\"0255501234\"},"
                + "\"NAME\":{\"OLD\":\"The \\\"Old\\\" \\\\ One\",\"NEW\":\"Line\\u000abreak\"},"
                + "\"COLOUR\":{\"OLD\":\"#5b3cc4\",\"NEW\":null}}");
  }
}
