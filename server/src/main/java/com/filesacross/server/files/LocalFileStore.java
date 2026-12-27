package com.filesacross.server.files;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.FilePurpose.Place;
import com.filesacross.core.files.FileStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Files in a folder on this computer, for development and every automatic test. Production doesn't
 * start with it, and uses {@link com.filesacross.server.aws.S3FileStore}.
 */
public class LocalFileStore implements FileStore {

  private final Path folder;
  private final Clock clock;

  public LocalFileStore(Path folder, Clock clock) {
    this.folder = folder;
    this.clock = clock;
  }

  @Override
  public void add(Place place, UUID name, byte[] content) {
    try {
      var file = file(place, name);
      Files.createDirectories(file.getParent());
      Files.write(file, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    } catch (IOException e) {
      throw new TemporarilyUnavailableException("The file could not be stored", e);
    }
  }

  @Override
  public Optional<byte[]> read(Place place, UUID name, int most) {
    try (var file = Files.newInputStream(file(place, name))) {
      return Optional.of(file.readNBytes(most + 1));
    } catch (NoSuchFileException _) {
      return Optional.empty();
    } catch (IOException e) {
      throw new TemporarilyUnavailableException("The file could not be read", e);
    }
  }

  /** The end stands in another file beside it. */
  @Override
  public void lock(Place place, UUID name) {
    try {
      if (!Files.exists(file(place, name))) {
        throw new TemporarilyUnavailableException("There is no such file to lock");
      }
      var until = clock.instant().plus(LOCKED);
      if (lockedUntil(place, name).isBefore(until)) {
        // Under another name first, so that a crash never leaves half of it.
        var whole = file(place, name).resolveSibling(name + ".lock-" + UUID.randomUUID());
        Files.writeString(whole, until.toString());
        Files.move(whole, lockFile(place, name), StandardCopyOption.ATOMIC_MOVE);
      }
    } catch (IOException e) {
      throw new TemporarilyUnavailableException("The file could not be locked", e);
    }
  }

  private Instant lockedUntil(Place place, UUID name) throws IOException {
    try {
      return Instant.parse(Files.readString(lockFile(place, name)));
    } catch (NoSuchFileException _) {
      return Instant.MIN;
    }
  }

  @Override
  public void remove(Place place, UUID name) {
    try {
      if (clock.instant().isBefore(lockedUntil(place, name))) {
        throw new TemporarilyUnavailableException("The file is locked");
      }
      Files.deleteIfExists(file(place, name));
      Files.deleteIfExists(lockFile(place, name));
    } catch (IOException e) {
      throw new TemporarilyUnavailableException("The file could not be removed", e);
    }
  }

  private Path lockFile(Place place, UUID name) {
    return file(place, name).resolveSibling(name + ".locked");
  }

  private Path file(Place place, UUID name) {
    return folder.resolve(place.name().toLowerCase(Locale.ROOT)).resolve(name.toString());
  }
}
