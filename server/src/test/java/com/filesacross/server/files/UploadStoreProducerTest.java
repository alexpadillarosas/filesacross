package com.filesacross.server.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.RemovalWork;
import com.filesacross.server.aws.RecordHelper;
import com.filesacross.server.aws.S3RecordStore;
import com.filesacross.server.aws.S3ScanStore;
import com.filesacross.server.aws.S3UploadStore;
import com.filesacross.server.aws.UploadHelper;
import com.filesacross.server.config.Settings;
import com.filesacross.server.config.Settings.Uploads;
import com.filesacross.server.config.UnsafeSettingsException;
import com.filesacross.transfers.requests.ReleaseWork;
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

  /** Received files have a store of their own, and production only the real one. */
  @ParameterizedTest
  @CsvSource({
    "AWS, com.filesacross.server.aws.S3RecordStore",
    "OFF_IN_PRODUCTION, com.filesacross.server.aws.S3RecordStore",
    "LOCAL, com.filesacross.server.files.LocalRecordStore",
    "OFF, com.filesacross.server.aws.RecordHelper"
  })
  void eachKindHasItsStoreOfTheRecords(Uploads kind, Class<?> store) {
    var producer = new UploadStoreProducer("http://127.0.0.1:1/invented", kind);
    assertThat(producer.recordStore()).isExactlyInstanceOf(store);
  }

  /** And so have the scans of forms on paper. */
  @ParameterizedTest
  @CsvSource({
    "AWS, com.filesacross.server.aws.S3ScanStore",
    "OFF_IN_PRODUCTION, com.filesacross.server.aws.S3ScanStore",
    "LOCAL, com.filesacross.server.files.LocalScanStore",
    "OFF, com.filesacross.server.aws.PaperHelper"
  })
  void eachKindHasItsStoreOfTheScans(Uploads kind, Class<?> store) {
    var producer = new UploadStoreProducer("http://127.0.0.1:1/invented", kind);
    assertThat(producer.scanStore(null)).isExactlyInstanceOf(store);
  }

  /**
   * A run of a release that was overtaken can delete a copy as long as it takes one question of
   * each open Delivery. Until then the original must still be there, or the practice has nothing.
   */
  @ParameterizedTest
  @EnumSource(
      value = Uploads.class,
      names = {"AWS", "OFF_IN_PRODUCTION", "LOCAL"})
  void anOriginalStaysLongerThanAnyRunOfARelease(Uploads kind) {
    var longest =
        new UploadStoreProducer("http://127.0.0.1:1/invented", kind).recordStore().longest();
    assertThat(ReleaseWork.longestOwned(longest)).isLessThan(RemovalWork.ORIGINAL_KEPT);
  }

  @Test
  void onThisComputerTheRecordsAreBesideWhatArrives() {
    for (var incoming :
        new String[] {"http://127.0.0.1:1/incoming", "http://127.0.0.1:1/incoming/"}) {
      assertThat(LocalRecordStore.recordsBeside(incoming)).isEqualTo("http://127.0.0.1:1/records");
    }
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
    var records = new UploadStoreProducer("", Uploads.OFF).recordStore();
    assertThat(records).isInstanceOf(RecordHelper.class);
    assertThatThrownBy(() -> records.copy(UUID.randomUUID(), "abc", 1))
        .isInstanceOf(TemporarilyUnavailableException.class);
    assertThatThrownBy(() -> records.remove(UUID.randomUUID()))
        .isInstanceOf(TemporarilyUnavailableException.class);
    var scans = new UploadStoreProducer("", Uploads.OFF).scanStore(null);
    assertThatThrownBy(() -> scans.sum(UUID.randomUUID(), "abc"))
        .isInstanceOf(TemporarilyUnavailableException.class);
    assertThatThrownBy(() -> scans.arrived(UUID.randomUUID(), "abc", 1, () -> {}))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }

  /** That the installed server reaches it is in infra/tests/check-release.sh. */
  @Test
  void theSocketIsTheOneOfTheUnit() throws IOException {
    assertThat(Files.readString(Path.of("../infra/server/units/filesacross-uploads.socket")))
        .contains("\nListenStream=" + S3UploadStore.SOCKET + "\n");
    assertThat(Files.readString(Path.of("../infra/server/units/filesacross-records.socket")))
        .contains("\nListenStream=" + S3RecordStore.SOCKET + "\n");
    assertThat(Files.readString(Path.of("../infra/server/units/filesacross-papers.socket")))
        .contains("\nListenStream=" + S3ScanStore.SOCKET + "\n");
  }
}
