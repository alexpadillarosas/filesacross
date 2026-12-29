package com.filesacross.server.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.outside.OutsideEntry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The name and the content of an entry are in S3OutsideStoreTest, for both stores together. */
class LocalOutsideStoreTest {

  private static final OutsideEntry ENTRY =
      new OutsideEntry(
          UUID.randomUUID(),
          3,
          UUID.randomUUID(),
          OutsideEntry.Kind.REQUEST_CLOSED,
          UUID.randomUUID(),
          UUID.randomUUID(),
          null,
          Instant.parse("2026-12-24T01:00:00Z"));

  @TempDir Path folder;

  @Test
  void whatCannotBeMovedLeavesNothing() throws IOException {
    // Something else is in its place.
    var place = Files.createDirectories(folder.resolve(ENTRY.name()));
    Files.writeString(place.resolve("invented"), "invented");
    assertThatThrownBy(() -> new LocalOutsideStore(folder).add(ENTRY))
        .isInstanceOf(TemporarilyUnavailableException.class);
    try (var left = Files.list(place.getParent())) {
      assertThat(left).containsExactly(place);
    }
  }

  @Test
  void theSameEntryAgainIsOneFile() throws IOException {
    var store = new LocalOutsideStore(folder);
    store.add(ENTRY);
    store.add(ENTRY);
    try (var left = Files.list(folder.resolve(ENTRY.line().toString()))) {
      assertThat(left).containsExactly(folder.resolve(ENTRY.name()));
    }
  }
}
