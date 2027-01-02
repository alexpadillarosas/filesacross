package com.filesacross.server.aws;

import java.nio.file.Path;
import java.time.Duration;

/**
 * Received files in Amazon S3. The server has no network, so it asks the program behind
 * filesacross-records.socket, which copies and moves inside the store, and the one behind
 * filesacross-downloads.socket, which signs an address for a browser: no file ever comes through
 * this server. Tested with a stand-in, and not yet with AWS.
 */
public class S3RecordStore extends RecordHelper {

  /** As in infra/server/units/filesacross-records.socket. */
  public static final Path SOCKET = Path.of("/run/filesacross-records.sock");

  /** As in infra/server/units/filesacross-downloads.socket. */
  public static final Path DOWNLOADS = Path.of("/run/filesacross-downloads.sock");

  /** One fewer than MaxConnections of that one. */
  private static final int LINKS_AT_ONCE = 4;

  private static final Duration LONGEST_WAIT = Duration.ofSeconds(5);

  /** Longer than RuntimeMaxSec in filesacross-records@.service. */
  private static final Duration LONGEST_ANSWER = Duration.ofSeconds(310);

  /** Longer than RuntimeMaxSec in filesacross-downloads@.service. */
  private static final Duration LONGEST_LINK = Duration.ofSeconds(12);

  public S3RecordStore(Path socket, Path downloads) {
    this(socket, downloads, LONGEST_WAIT, LONGEST_ANSWER, LONGEST_LINK);
  }

  S3RecordStore(
      Path socket,
      Path downloads,
      Duration longestWait,
      Duration longestAnswer,
      Duration longestLink) {
    // Together one fewer than MaxConnections of the socket.
    super(
        new HelperSocket(socket, "store of the Records", 1, longestWait, longestAnswer)::ask,
        new HelperSocket(socket, "store of the Records", 1, longestWait, longestAnswer)::ask,
        new HelperSocket(socket, "store of the Records", 1, longestWait, longestAnswer)::ask,
        new HelperSocket(downloads, "downloads", LINKS_AT_ONCE, longestWait, longestLink)::ask,
        longestWait.plus(longestAnswer));
  }
}
