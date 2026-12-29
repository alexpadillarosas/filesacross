package com.filesacross.server.testing;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** The log outside the database, in the folder that takes the place of Amazon S3. */
public final class OutsideFiles {

  private static final Path FOLDER = StoredFiles.FOLDER.resolve("outside-log");

  private OutsideFiles() {}

  public static void clear() {
    paths().forEach(OutsideFiles::delete);
  }

  /** The name of each entry, in the order of their numbers. */
  public static List<String> names() {
    return paths().stream().map(file -> file.getFileName().toString()).toList();
  }

  /** What each one says, in the same order. */
  public static List<String> all() {
    return paths().stream().map(OutsideFiles::read).toList();
  }

  private static List<Path> paths() {
    if (!Files.isDirectory(FOLDER)) {
      return List.of();
    }
    try (var files = Files.walk(FOLDER)) {
      return files.filter(Files::isRegularFile).sorted().toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String read(Path file) {
    try {
      return Files.readString(file);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void delete(Path file) {
    try {
      Files.delete(file);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
