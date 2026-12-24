package com.filesacross.server.testing;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Remembers every invented email address, password, code, key and token that the tests use.
 * scripts/check-java.sh then looks for them in the logs of the whole run (Q-15).
 */
public final class KnownSecrets {

  private static final Path FILE = Path.of("target/known-secrets.txt");

  private KnownSecrets() {}

  public static synchronized String remember(String secret) {
    try {
      Files.createDirectories(FILE.getParent());
      Files.writeString(FILE, secret + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return secret;
  }
}
