package com.filesacross.server.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.FilePurpose.Place;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalFileStoreTest {

  private static final UUID NAME = UUID.randomUUID();

  @TempDir Path folder;

  @Test
  void keepsAFileUntilItIsRemoved() {
    var store = new LocalFileStore(folder.resolve("new"));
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
    var store = new LocalFileStore(folder);
    store.add(Place.EVIDENCE, NAME, new byte[] {1});
    assertThatThrownBy(() -> store.add(Place.EVIDENCE, NAME, new byte[] {2}))
        .isInstanceOf(TemporarilyUnavailableException.class);
    assertThat(store.read(Place.EVIDENCE, NAME, 1)).contains(new byte[] {1});
  }

  @Test
  void aBrokenFolderIsAFailure() throws IOException {
    var store = new LocalFileStore(folder);
    Files.createDirectories(folder.resolve("evidence").resolve(NAME.toString()).resolve("more"));
    assertThatThrownBy(() -> store.read(Place.EVIDENCE, NAME, 1))
        .isInstanceOf(TemporarilyUnavailableException.class);
    assertThatThrownBy(() -> store.remove(Place.EVIDENCE, NAME))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }
}
