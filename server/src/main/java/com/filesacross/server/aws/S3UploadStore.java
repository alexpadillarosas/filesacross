package com.filesacross.server.aws;

import java.nio.file.Path;
import java.time.Duration;

/**
 * Incoming files in Amazon S3. The server has no network, so it asks the program behind
 * filesacross-uploads.socket. That one isn't the socket for signed forms, so busy uploads never
 * hold up a signature. Tested with a stand-in, and not yet with AWS.
 */
public class S3UploadStore extends UploadHelper {

  /** As in infra/server/units/filesacross-uploads.socket. */
  public static final Path SOCKET = Path.of("/run/filesacross-uploads.sock");

  /** One fewer than MaxConnections of the socket. */
  private static final int AT_ONCE = 3;

  private static final Duration LONGEST_WAIT = Duration.ofSeconds(5);

  /** Longer than RuntimeMaxSec in filesacross-uploads@.service. */
  private static final Duration LONGEST_ANSWER = Duration.ofSeconds(22);

  /** Of one question, with the wait for a place. */
  public static final Duration LONGEST_QUESTION = LONGEST_WAIT.plus(LONGEST_ANSWER);

  public S3UploadStore(Path socket) {
    this(socket, LONGEST_WAIT, LONGEST_ANSWER);
  }

  S3UploadStore(Path socket, Duration longestWait, Duration longestAnswer) {
    super(new HelperSocket(socket, "upload store", AT_ONCE, longestWait, longestAnswer)::ask);
  }
}
