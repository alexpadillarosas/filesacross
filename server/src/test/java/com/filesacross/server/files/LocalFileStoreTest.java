package com.filesacross.server.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.FilePurpose.Place;
import com.filesacross.core.files.FileStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalFileStoreTest {

  private static final UUID NAME = UUID.randomUUID();

  @TempDir Path folder;

  private final Clock clock = Clock.systemUTC();

  @Test
  void keepsAFileUntilItIsRemoved() {
    var store = new LocalFileStore(folder.resolve("new"), clock);
    assertThat(store.read(Place.EVIDENCE, NAME, 3)).isEmpty();
    store.add(Place.EVIDENCE, NAME, new byte[] {1, 2, 3});
    assertThat(store.read(Place.EVIDENCE, NAME, 3)).contains(new byte[] {1, 2, 3});
    // One more than wanted, so that somebody notices a longer file.
    assertThat(store.read(Place.EVIDENCE, NAME, 1)).contains(new byte[] {1, 2});
    store.remove(Place.EVIDENCE, NAME);
    store.remove(Place.EVIDENCE, NAME);
    assertThat(store.read(Place.EVIDENCE, NAME, 3)).isEmpty();
  }

  @Test
  void neverReplacesAFile() {
    var store = new LocalFileStore(folder, clock);
    store.add(Place.EVIDENCE, NAME, new byte[] {1});
    assertThatThrownBy(() -> store.add(Place.EVIDENCE, NAME, new byte[] {2}))
        .isInstanceOf(TemporarilyUnavailableException.class);
    assertThat(store.read(Place.EVIDENCE, NAME, 1)).contains(new byte[] {1});
  }

  @Test
  void aBrokenFolderIsAFailure() throws IOException {
    var store = new LocalFileStore(folder, clock);
    Files.createDirectories(folder.resolve("evidence").resolve(NAME.toString()).resolve("more"));
    assertThatThrownBy(() -> store.read(Place.EVIDENCE, NAME, 1))
        .isInstanceOf(TemporarilyUnavailableException.class);
    assertThatThrownBy(() -> store.remove(Place.EVIDENCE, NAME))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }

  /**
   * Stricter than the store of production, which hides a locked file without a complaint and only
   * never removes it for good.
   */
  @Test
  void aLockedFileStaysUntilTheEnd() {
    var store = new LocalFileStore(folder, clock);
    assertThatThrownBy(() -> store.lock(Place.EVIDENCE, NAME))
        .isInstanceOf(TemporarilyUnavailableException.class);
    store.add(Place.EVIDENCE, NAME, new byte[] {1});
    store.lock(Place.EVIDENCE, NAME);

    var almost = new LocalFileStore(folder, Clock.offset(clock, FileStore.LOCKED.minusMinutes(1)));
    assertThatThrownBy(() -> almost.remove(Place.EVIDENCE, NAME))
        .isInstanceOf(TemporarilyUnavailableException.class);
    assertThat(store.read(Place.EVIDENCE, NAME, 1)).contains(new byte[] {1});

    // Again moves the end on, and an older clock never moves it back.
    almost.lock(Place.EVIDENCE, NAME);
    store.lock(Place.EVIDENCE, NAME);
    var after = new LocalFileStore(folder, Clock.offset(clock, FileStore.LOCKED.plusMinutes(1)));
    assertThatThrownBy(() -> after.remove(Place.EVIDENCE, NAME))
        .isInstanceOf(TemporarilyUnavailableException.class);
    var end = new LocalFileStore(folder, Clock.offset(clock, FileStore.LOCKED.multipliedBy(2)));
    end.remove(Place.EVIDENCE, NAME);
    assertThat(store.read(Place.EVIDENCE, NAME, 1)).isEmpty();
  }

  /** It takes the place of the one before in one step, so nobody ever finds half of it. */
  @Test
  void aLockIsWrittenWhole() throws IOException {
    var store = new LocalFileStore(folder, clock);
    store.add(Place.EVIDENCE, NAME, new byte[] {1});
    store.lock(Place.EVIDENCE, NAME);
    var lock = folder.resolve("evidence").resolve(NAME + ".locked");
    var before = Files.readString(lock);
    var same = Files.createLink(folder.resolve("same"), lock);
    new LocalFileStore(folder, Clock.offset(clock, Duration.ofDays(1))).lock(Place.EVIDENCE, NAME);
    assertThat(Files.readString(lock)).isNotEqualTo(before);
    assertThat(Files.readString(same)).isEqualTo(before);
    try (var files = Files.list(folder.resolve("evidence"))) {
      assertThat(files).hasSize(2);
    }
  }
}
