package com.filesacross.server.aws;

import java.nio.file.Path;
import java.time.Duration;

/**
 * Received files in Amazon S3. The server has no network, so it asks the program behind
 * filesacross-records.socket, which copies inside the store: no file ever comes through this
 * server. Tested with a stand-in, and not yet with AWS.
 */
public class S3RecordStore extends RecordHelper {

  /** As in infra/server/units/filesacross-records.socket. */
  public static final Path SOCKET = Path.of("/run/filesacross-records.sock");

  private static final Duration LONGEST_WAIT = Duration.ofSeconds(5);

  /** Longer than RuntimeMaxSec in filesacross-records@.service. */
  private static final Duration LONGEST_ANSWER = Duration.ofSeconds(310);

  public S3RecordStore(Path socket) {
    this(socket, LONGEST_WAIT, LONGEST_ANSWER);
  }

  S3RecordStore(Path socket, Duration longestWait, Duration longestAnswer) {
    // Together one fewer than MaxConnections of the socket.
    super(
        new HelperSocket(socket, "store of the Records", 1, longestWait, longestAnswer)::ask,
        new HelperSocket(socket, "store of the Records", 1, longestWait, longestAnswer)::ask,
        longestWait.plus(longestAnswer));
  }
}
