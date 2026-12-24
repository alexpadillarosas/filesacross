package com.filesacross.core.history;

import static org.assertj.core.api.Assertions.assertThat;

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
}
