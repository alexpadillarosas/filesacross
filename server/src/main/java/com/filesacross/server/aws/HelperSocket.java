package com.filesacross.server.aws;

import com.filesacross.core.TemporarilyUnavailableException;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Asks a small program on the same computer, which can reach AWS and does only one kind of thing.
 * One line goes there. The answer is everything until the program closes the connection.
 */
class HelperSocket {

  private static final int LONGEST_ANSWER = 100_000;

  private final Path socket;

  /** For messages, such as "encryption service". */
  private final String name;

  private final Semaphore places;
  private final Duration longestWait;
  private final Duration longestAnswer;

  /**
   * @param atOnce fewer than MaxConnections of the socket, which drops the others. Here they wait
   * @param longestWait for a place
   * @param longestAnswer always the whole time, however long the wait for a place was. It must be
   *     longer than RuntimeMaxSec of the program, so that a place is never free while its
   *     connection is still open there
   */
  HelperSocket(Path socket, String name, int atOnce, Duration longestWait, Duration longestAnswer) {
    this.socket = socket;
    this.name = name;
    this.places = new Semaphore(atOnce, true);
    this.longestWait = longestWait;
    this.longestAnswer = longestAnswer;
  }

  /**
   * @param question one line, without its end
   */
  String ask(String question) {
    try {
      if (!places.tryAcquire(longestWait.toNanos(), TimeUnit.NANOSECONDS)) {
        throw new TemporarilyUnavailableException("Too many are waiting for the " + name);
      }
      try {
        return askInTime(question + "\n");
      } finally {
        places.release();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new TemporarilyUnavailableException("Interrupted while asking the " + name, e);
    }
  }

  private String askInTime(String question) throws InterruptedException {
    var answer = new CompletableFuture<String>();
    try (var channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
      // Such a connection has no time limit of its own. Closing it ends the other thread.
      Thread.ofVirtual().start(() -> exchange(channel, question, answer));
      return answer.get(longestAnswer.toNanos(), TimeUnit.NANOSECONDS);
    } catch (IOException | ExecutionException | TimeoutException e) {
      throw new TemporarilyUnavailableException("The " + name + " doesn't answer", e);
    }
  }

  private void exchange(SocketChannel channel, String question, CompletableFuture<String> answer) {
    try {
      channel.connect(UnixDomainSocketAddress.of(socket));
      var out = StandardCharsets.US_ASCII.encode(question);
      while (out.hasRemaining()) {
        channel.write(out);
      }
      var in = ByteBuffer.allocate(LONGEST_ANSWER);
      while (in.hasRemaining() && channel.read(in) >= 0) {
        // until the other side closes
      }
      answer.complete(StandardCharsets.US_ASCII.decode(in.flip()).toString());
    } catch (IOException e) {
      answer.completeExceptionally(e);
    }
  }
}
