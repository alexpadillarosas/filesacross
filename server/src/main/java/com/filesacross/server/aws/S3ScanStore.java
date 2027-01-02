package com.filesacross.server.aws;

import java.nio.file.Path;
import java.time.Duration;

/**
 * Scans of forms on paper in Amazon S3. The server has no network, so it asks the program behind
 * filesacross-papers.socket, and passes on what that one gives without keeping it. Tested with a
 * stand-in, and not yet with AWS.
 */
public class S3ScanStore extends PaperHelper {

  /** As in infra/server/units/filesacross-papers.socket. */
  public static final Path SOCKET = Path.of("/run/filesacross-papers.sock");

  /**
   * How many scans go out at once, twice as many as one practice can open. Together with the one
   * that is copied, one fewer than MaxConnections of the socket.
   */
  static final int AT_ONCE = 4;

  private static final Duration LONGEST_WAIT = Duration.ofSeconds(5);

  /** Longer than the program gives itself to sum one up or to keep one: LONGEST in paper-one. */
  private static final Duration LONGEST_COPY = Duration.ofSeconds(33);

  /** Whoever confirms waits until the one before is ready, which is never long. */
  private static final Duration LONGEST_WAIT_TO_COPY = LONGEST_COPY.plusSeconds(2);

  /** As in paper-one, so that a line of 1 Mbit/s is enough. */
  private static final int BYTES_A_SECOND = 100_000;

  public S3ScanStore(Path socket) {
    this(socket, LONGEST_WAIT, LONGEST_WAIT_TO_COPY, LONGEST_COPY);
  }

  S3ScanStore(Path socket, Duration longestWait, Duration longestWaitToCopy, Duration longest) {
    super(
        new HelperSocket(socket, "store of the scans", 1, longestWaitToCopy, longest)::ask,
        giving(
            new HelperSocket(socket, "store of the scans", AT_ONCE, longestWait, longest),
            longest));
  }

  /** The longer the scan, the more time it has, and a little more than the program gives itself. */
  private static Giving giving(HelperSocket helper, Duration longest) {
    return (question, most, ended) ->
        helper.stream(question, longest.plusSeconds(most / BYTES_A_SECOND), ended);
  }
}
