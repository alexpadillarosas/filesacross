package com.filesacross.server.files;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.FileCheck;
import com.filesacross.server.aws.CheckHelper;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * Looks into incoming files on this computer, for development and the browser tests. It starts the
 * same two programs as production, with the same limits for memory and time, but nothing keeps them
 * from the network or from other files here. Production can't start with it: {@link
 * UploadStoreProducer}.
 */
class LocalFiles implements FileCheck {

  static final Path FETCH = Path.of("infra/server/bin/fetch-one");
  static final Path CHECK = Path.of("infra/server/bin/check-one");

  private final String address;
  private final Path fetch;
  private final Path check;
  private final Map<String, String> more;

  LocalFiles(String address) {
    this(FETCH, CHECK, address, Map.of("CHECK_SERVER", ownFolder()));
  }

  /**
   * @param more for the environment of the programs
   */
  LocalFiles(Path fetch, Path check, String address, Map<String, String> more) {
    this.fetch = fetch;
    this.check = check;
    this.address = address;
    this.more = more;
  }

  /** The one with quarkus-run.jar, which this server was started with, and all libraries. */
  private static String ownFolder() {
    var started = Path.of(System.getProperty("java.class.path").split(File.pathSeparator)[0]);
    return String.valueOf(started.toAbsolutePath().getParent());
  }

  /** Each check has a folder of its own here. */
  @Override
  public boolean endAll() {
    return true;
  }

  @Override
  public Duration longest() {
    return Duration.ofMinutes(12);
  }

  @Override
  public Answer look(Question question) {
    return inFolder(folder -> {
      var with = new HashMap<>(more);
      with.put("CHECK_FOLDER", folder.toString());
      return new CheckHelper(
              asked -> LocalUploadStore.ask(fetch, address, with, asked, true),
              asked -> LocalUploadStore.ask(check, address, with, asked, false))
          .look(question);
    });
  }

  /** Gives one file to this work, and removes it afterwards. */
  <T> T with(UUID name, String tag, long size, long room, Function<Path, T> work) {
    return inFolder(folder -> {
      var with = new HashMap<>(more);
      with.put("CHECK_FOLDER", folder.toString());
      var question = "fetch %s %s %d %d".formatted(name, tag, size, room);
      if (!LocalUploadStore.ask(fetch, address, with, question, true).equals("ok\n")) {
        throw new TemporarilyUnavailableException("A file could not be fetched");
      }
      return work.apply(folder.resolve(name.toString()));
    });
  }

  private static <T> T inFolder(Function<Path, T> work) {
    try {
      var folder = Files.createTempDirectory("filesacross-check");
      try {
        return work.apply(folder);
      } finally {
        try (var left = Files.walk(folder)) {
          for (var one : left.sorted(Comparator.reverseOrder()).toList()) {
            Files.delete(one);
          }
        }
      }
    } catch (IOException e) {
      throw new TemporarilyUnavailableException("The folder of the check can't be used", e);
    }
  }
}
