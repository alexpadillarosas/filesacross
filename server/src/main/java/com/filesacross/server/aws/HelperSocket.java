package com.filesacross.server.aws;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.ScanStore.Content;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Asks a small program on the same computer, which can reach AWS and does only one kind of thing.
 * One line goes there, and sometimes a file after it. The answer is everything until the program
 * closes the connection.
 */
class HelperSocket {

  private static final int LONGEST_ANSWER = 100_000;

  /** What is in memory of an answer that is passed on. */
  private static final int PIECE = 64 * 1024;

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
   * @throws HelperMissingException also when the program ended before it read this line
   */
  String ask(String question) {
    try {
      var answer = ask((question + "\n").getBytes(StandardCharsets.US_ASCII), LONGEST_ANSWER);
      return new String(answer, StandardCharsets.US_ASCII);
    } catch (HelperMissingException e) {
      throw e;
    } catch (TemporarilyUnavailableException e) {
      if (e.getCause() instanceof ExecutionException ended
          && ended.getCause() instanceof IOException) {
        // The system breaks a connection off only while something of the question lies there
        // unread.
        throw new HelperMissingException("The " + name + " didn't read the question", e);
      }
      throw e;
    }
  }

  /**
   * @param question with the end of its line
   * @param most bytes that the answer can have. The rest is never read
   */
  byte[] ask(byte[] question, int most) {
    try {
      if (!places.tryAcquire(longestWait.toNanos(), TimeUnit.NANOSECONDS)) {
        throw new TemporarilyUnavailableException("Too many are waiting for the " + name);
      }
      try {
        return askInTime(question, most);
      } finally {
        places.release();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new TemporarilyUnavailableException("Interrupted while asking the " + name, e);
    }
  }

  /**
   * For an answer that is too long for the memory. Its place is taken until whoever reads it closes
   * it, and never longer than this time: then the connection ends, however much was read.
   *
   * @param question one line, without its end
   * @param longest as for the answers that come whole
   * @param ended runs once the place is free again, also without an answer
   * @return nothing when the program says that there is no such file, or another one
   */
  Optional<Content> stream(String question, Duration longest, Runnable ended) {
    try {
      if (!places.tryAcquire(longestWait.toNanos(), TimeUnit.NANOSECONDS)) {
        throw new TemporarilyUnavailableException("Too many are waiting for the " + name);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new TemporarilyUnavailableException("Interrupted while asking the " + name, e);
    }
    var over = new CountDownLatch(1);
    var channel = openOrFree();
    // Only this one closes the connection and frees the place, so both happen exactly once. It also
    // ends whatever the other thread does with the connection at that moment.
    Thread.ofVirtual()
        .start(() -> {
          try {
            over.await(longest.toNanos(), TimeUnit.NANOSECONDS);
          } catch (InterruptedException _) {
            // Nobody interrupts it, and it ends either way.
          } finally {
            close(channel);
            places.release();
            ended.run();
          }
        });
    var given = Optional.<Content>empty();
    try {
      channel.connect(UnixDomainSocketAddress.of(socket));
      var out = ByteBuffer.wrap((question + "\n").getBytes(StandardCharsets.US_ASCII));
      while (out.hasRemaining()) {
        channel.write(out);
      }
      var in = new BufferedInputStream(Channels.newInputStream(channel), PIECE);
      given = GivenContent.read(in, over::countDown);
      return given;
    } catch (IOException e) {
      throw new TemporarilyUnavailableException("The " + name + " doesn't answer", e);
    } finally {
      if (given.isEmpty()) {
        over.countDown();
      }
    }
  }

  /** With a place, which is free again when this fails. */
  private SocketChannel openOrFree() {
    try {
      return SocketChannel.open(StandardProtocolFamily.UNIX);
    } catch (IOException e) {
      places.release();
      throw new TemporarilyUnavailableException("The " + name + " can't be asked", e);
    }
  }

  private static void close(SocketChannel channel) {
    try {
      channel.close();
    } catch (IOException _) {
      // It is over in any case.
    }
  }

  private byte[] askInTime(byte[] question, int most) throws InterruptedException {
    var answer = new CompletableFuture<byte[]>();
    try (var channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
      // Such a connection has no time limit of its own. Closing it ends the other thread.
      Thread.ofVirtual().start(() -> exchange(channel, question, most, answer));
      return answer.get(longestAnswer.toNanos(), TimeUnit.NANOSECONDS);
    } catch (ExecutionException e) {
      if (e.getCause() instanceof HelperMissingException missing) {
        throw missing;
      }
      throw new TemporarilyUnavailableException("The " + name + " doesn't answer", e);
    } catch (IOException | TimeoutException e) {
      throw new TemporarilyUnavailableException("The " + name + " doesn't answer", e);
    }
  }

  private void exchange(
      SocketChannel channel, byte[] question, int most, CompletableFuture<byte[]> answer) {
    try {
      channel.connect(UnixDomainSocketAddress.of(socket));
    } catch (IOException e) {
      answer.completeExceptionally(
          new HelperMissingException("The " + name + " can't be reached", e));
      return;
    }
    try {
      var out = ByteBuffer.wrap(question);
      while (out.hasRemaining()) {
        channel.write(out);
      }
      var in = ByteBuffer.allocate(most);
      while (in.hasRemaining() && channel.read(in) >= 0) {
        // until the other side closes
      }
      answer.complete(Arrays.copyOf(in.array(), in.position()));
    } catch (IOException e) {
      answer.completeExceptionally(e);
    }
  }
}
