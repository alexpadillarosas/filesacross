package com.filesacross.server.testing;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** What lies in the folder that takes the place of Amazon S3. */
public final class StoredFiles {

  public static final Path FOLDER = Path.of("target/test-files");

  private static final Path EVIDENCE = FOLDER.resolve("evidence");

  private StoredFiles() {}

  public static void clear() {
    names().forEach(name -> remove(name));
  }

  /** Of the files in "evidence". */
  public static List<String> names() {
    if (!Files.isDirectory(EVIDENCE)) {
      return List.of();
    }
    try (var files = Files.list(EVIDENCE)) {
      return files.map(file -> file.getFileName().toString()).sorted().toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public static byte[] read(String name) {
    try {
      return Files.readAllBytes(EVIDENCE.resolve(name));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Whatever was there before. No program of ours does that. */
  public static void put(String name, byte[] content) {
    try {
      Files.createDirectories(EVIDENCE);
      Files.write(EVIDENCE.resolve(name), content);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public static void remove(String name) {
    try {
      Files.deleteIfExists(EVIDENCE.resolve(name));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
