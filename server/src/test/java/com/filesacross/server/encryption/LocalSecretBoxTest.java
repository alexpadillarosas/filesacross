package com.filesacross.server.encryption;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.server.aws.KmsSecretBox;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LocalSecretBoxTest {

  private static final UUID OWNER = UUID.randomUUID();
  private static final byte[] SECRET = "invented secret".getBytes();

  private final LocalSecretBox box = new LocalSecretBox("dev-only-one");

  @Test
  void opensWhatItClosedAndNeverClosesTheSameWayTwice() {
    var closed = box.close(SECRET, OWNER);

    assertThat(box.open(closed, OWNER)).isEqualTo(SECRET);
    assertThat(new String(closed)).doesNotContain("invented");
    assertThat(box.close(SECRET, OWNER)).isNotEqualTo(closed);
  }

  @Test
  void refusesAnotherOwnerAnotherKeyAndAChangedValue() {
    var closed = box.close(SECRET, OWNER);

    assertThatThrownBy(() -> box.open(closed, UUID.randomUUID()))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new LocalSecretBox("dev-only-two").open(closed, OWNER))
        .isInstanceOf(IllegalStateException.class);
    closed[closed.length - 1] ^= 1;
    assertThatThrownBy(() -> box.open(closed, OWNER)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void theSettingChoosesTheAdapter() {
    var producer = new SecretBoxProducer();
    assertThat(producer.secretBox("aws-kms")).isInstanceOf(KmsSecretBox.class);
    assertThat(producer.secretBox("dev-only-one")).isInstanceOf(LocalSecretBox.class);
  }
}
