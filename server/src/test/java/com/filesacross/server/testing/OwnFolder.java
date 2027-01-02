package com.filesacross.server.testing;

import java.nio.file.Path;

/**
 * Folders in target that no other process of the tests uses. The server's tests run in several
 * processes at the same time (server/pom.xml), each with a database of its own.
 */
public final class OwnFolder {

  /** Surefire sets it. It is missing when an editor runs a test. */
  private static final String PROCESS = System.getProperty("filesacross.test-process", "");

  private OwnFolder() {}

  public static Path of(String name) {
    return Path.of("target/" + name + PROCESS);
  }

  /** What the build of the running test server wrote about its API. */
  public static Path openApi(String app) {
    return of("openapi").resolve("openapi-%s.json".formatted(app));
  }
}
