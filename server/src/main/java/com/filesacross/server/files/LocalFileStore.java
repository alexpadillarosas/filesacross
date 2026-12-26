package com.filesacross.server.files;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.FilePurpose.Place;
import com.filesacross.core.files.FileStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Files in a folder on this computer, for development and every automatic test. Production doesn't
 * start with it, and uses {@link com.filesacross.server.aws.S3FileStore}.
 */
public class LocalFileStore implements FileStore {

  private final Path folder;

  public LocalFileStore(Path folder) {
    this.folder = folder;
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

  @Override
  public void remove(Place place, UUID name) {
    try {
      Files.deleteIfExists(file(place, name));
    } catch (IOException e) {
      throw new TemporarilyUnavailableException("The file could not be removed", e);
    }
  }

  private Path file(Place place, UUID name) {
    return folder.resolve(place.name().toLowerCase(Locale.ROOT)).resolve(name.toString());
  }
}
