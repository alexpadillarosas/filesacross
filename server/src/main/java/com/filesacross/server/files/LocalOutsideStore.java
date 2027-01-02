package com.filesacross.server.files;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.outside.OutsideEntry;
import com.filesacross.core.outside.OutsideStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/**
 * The log outside the database in a folder on this computer, for development and every automatic
 * test. Production doesn't start with it, and uses {@link
 * com.filesacross.server.aws.S3OutsideStore}. The names are the same in both.
 */
public class LocalOutsideStore implements OutsideStore {

  private final Path folder;

  public LocalOutsideStore(Path folder) {
    this.folder = folder;
  }

  @Override
  public void add(OutsideEntry entry) {
    var place = folder.resolve(entry.name());
    // Under another name first, so that a crash never leaves half of it.
    var whole = place.resolveSibling(".new-" + UUID.randomUUID());
    try {
      Files.createDirectories(place.getParent());
      try {
        Files.writeString(whole, entry.text() + "\n");
        Files.move(whole, place, StandardCopyOption.ATOMIC_MOVE);
      } finally {
        Files.deleteIfExists(whole);
      }
    } catch (IOException e) {
      throw new TemporarilyUnavailableException("The entry could not be written", e);
    }
  }
}
