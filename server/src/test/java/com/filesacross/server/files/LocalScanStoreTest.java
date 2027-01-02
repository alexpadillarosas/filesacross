package com.filesacross.server.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The stand-in on this computer starts a program for each scan, and none stays behind. */
class LocalScanStoreTest {

  @TempDir private Path folder;

  private final CountDownLatch ended = new CountDownLatch(1);

  /** A program that says this, and would then go on for a minute. */
  private LocalScanStore saying(String answer) throws IOException {
    var program = folder.resolve("program");
    Files.writeString(
        program,
        "#!/bin/sh\necho $$ > '%s'\nread -r line\nprintf '%s'\nexec sleep 60\n"
            .formatted(folder.resolve("id"), answer));
    Files.setPosixFilePermissions(program, PosixFilePermissions.fromString("rwx------"));
    return new LocalScanStore(program, "http://127.0.0.1:1/invented", null);
  }

  private void assertEnded() throws Exception {
    assertThat(ended.await(20, TimeUnit.SECONDS)).isTrue();
    var id = Long.parseLong(Files.readString(folder.resolve("id")).strip());
    assertThat(ProcessHandle.of(id).filter(ProcessHandle::isAlive)).isEmpty();
  }

  @Test
  void aProgramThatFailedIsEnded() throws Exception {
    var store = saying("failed\\n");
    assertThatThrownBy(() -> store.arrived(UUID.randomUUID(), "abc", 9, ended::countDown))
        .isInstanceOf(TemporarilyUnavailableException.class);
    assertEnded();
  }

  @Test
  void aProgramThatHasNoFileIsEnded() throws Exception {
    assertThat(saying("missing\\n").arrived(UUID.randomUUID(), "abc", 9, ended::countDown))
        .isEmpty();
    assertEnded();
  }

  /** Somebody read a part, and went away. */
  @Test
  void aProgramWhoseReaderWentAwayIsEnded() throws Exception {
    var content =
        saying("ok 9\\nabc").arrived(UUID.randomUUID(), "abc", 9, ended::countDown).orElseThrow();
    assertThat(content.stream().readNBytes(3)).hasSize(3);
    assertThat(ended.await(Duration.ofMillis(200).toMillis(), TimeUnit.MILLISECONDS)).isFalse();
    content.close();
    assertEnded();
  }
}
