package com.filesacross.server.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.server.aws.S3UploadStore;
import com.filesacross.server.aws.UploadHelper;
import com.filesacross.server.config.Settings;
import com.filesacross.server.config.Settings.Uploads;
import com.filesacross.server.config.UnsafeSettingsException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Where files go to, and whether anybody can send one. The tests of the server replace both. */
class UploadStoreProducerTest {

  /** With uploads switched off, production still removes what is there. */
  @ParameterizedTest
  @CsvSource({
    "AWS, true, com.filesacross.server.aws.S3UploadStore",
    "OFF_IN_PRODUCTION, false, com.filesacross.server.aws.S3UploadStore",
    "LOCAL, true, com.filesacross.server.files.LocalUploadStore",
    "OFF, false, com.filesacross.server.aws.UploadHelper"
  })
  void eachKindHasItsStoreAndItsSwitch(Uploads kind, boolean isOn, Class<?> store) {
    var producer = new UploadStoreProducer("http://127.0.0.1:1/invented", kind);
    assertThat(producer.uploadSwitch().isOn()).isEqualTo(isOn);
    assertThat(producer.uploadStore()).isExactlyInstanceOf(store);
  }

  /**
   * Production starts with no stand-in for the scanner or for the check: the one setting that would
   * choose them is refused there (SettingsTest), and what is left has only the real ones.
   */
  @ParameterizedTest
  @CsvSource({
    "AWS, com.filesacross.server.aws.ScanHelper, com.filesacross.server.aws.CheckHelper",
    "OFF_IN_PRODUCTION, com.filesacross.server.aws.ScanHelper, com.filesacross.server.aws.CheckHelper",
    "LOCAL, com.filesacross.server.files.LocalScanner, com.filesacross.server.files.LocalFiles"
  })
  void eachKindHasItsScannerAndItsCheck(Uploads kind, Class<?> scanner, Class<?> check) {
    var producer = new UploadStoreProducer("http://127.0.0.1:1/invented", kind);
    assertThat(producer.scanResults()).isExactlyInstanceOf(scanner);
    assertThat(producer.fileCheck()).isExactlyInstanceOf(check);
  }

  @ParameterizedTest
  @ValueSource(strings = {"http://127.0.0.1:24332/incoming", "local", "stand-in"})
  void productionRefusesTheStandIns(String uploads) {
    assertThatThrownBy(() -> Settings.uploads(uploads, "prod"))
        .isInstanceOf(UnsafeSettingsException.class);
  }

  @Test
  void withoutAStoreNothingIsScannedOrChecked() {
    var producer = new UploadStoreProducer("", Uploads.OFF);
    assertThat(producer.scanResults().next()).isEmpty();
    assertThatThrownBy(() -> producer.scanResults().scanAgain(UUID.randomUUID()))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }

  /** So that a new kind gets a line above. */
  @ParameterizedTest
  @EnumSource(Uploads.class)
  void noOtherKindIsKnown(Uploads kind) {
    assertThat(kind.name()).isIn("AWS", "OFF_IN_PRODUCTION", "LOCAL", "OFF");
  }

  @Test
  void withoutAStoreNothingIsKnown() {
    var store = new UploadStoreProducer("", Uploads.OFF).uploadStore();
    assertThat(store).isInstanceOf(UploadHelper.class);
    assertThatThrownBy(() -> store.find(UUID.randomUUID()))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }

  /** That the installed server reaches it is in infra/tests/check-release.sh. */
  @Test
  void theSocketIsTheOneOfTheUnit() throws IOException {
    assertThat(Files.readString(Path.of("../infra/server/units/filesacross-uploads.socket")))
        .contains("\nListenStream=" + S3UploadStore.SOCKET + "\n");
  }
}
