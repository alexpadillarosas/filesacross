package com.filesacross.server.files;

import com.filesacross.server.aws.RecordHelper;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

/**
 * Received files in the store on this computer, for development and the browser tests. As {@link
 * LocalUploadStore}, it starts the same program as production, and production can't start with it.
 */
class LocalRecordStore extends RecordHelper {

  static final Path HELPER = Path.of("infra/server/bin/record-one");

  /** Beside it. */
  private static final String DOWNLOADS = "download-one";

  /** As the time that the program gives itself here, and a little more. */
  private static final Duration LONGEST = Duration.ofSeconds(22);

  /**
   * @param incoming the address of the store in which files arrive. The Records are beside it, and
   *     so are the blocked files
   */
  LocalRecordStore(Path helper, String incoming) {
    this(
        helper,
        incoming,
        Map.of(
            "RECORDS_ADDRESS",
            recordsBeside(incoming),
            "LOCKED_ADDRESS",
            lockedBeside(incoming),
            "RECORD_SECONDS",
            "20"));
  }

  /**
   * @param more for the environment of the program
   */
  LocalRecordStore(Path helper, String incoming, Map<String, String> more) {
    super(
        question -> LocalUploadStore.ask(helper, incoming, more, question, true),
        question -> LocalUploadStore.ask(helper, incoming, more, question, true),
        question -> LocalUploadStore.ask(helper, incoming, more, question, true),
        question ->
            LocalUploadStore.ask(helper.resolveSibling(DOWNLOADS), incoming, more, question, true),
        LONGEST);
  }

  /** The same address with another last part, which scripts/lib.sh makes too. */
  static String recordsBeside(String incoming) {
    return incoming.replaceFirst("/[^/]+/?$", "/records");
  }

  /** The same for the store of blocked files. */
  static String lockedBeside(String incoming) {
    return incoming.replaceFirst("/[^/]+/?$", "/locked");
  }
}
