package com.filesacross.server.aws;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.encryption.SecretBox;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/**
 * Encrypts with a key that never leaves AWS KMS. This server has no network and can't read the AWS
 * access of its computer, on purpose. So it asks a small program on the same computer, which can do
 * nothing but this: infra/server/bin/kms-one. One line goes there and one comes back:
 *
 * <pre>
 *   encrypt|decrypt &lt;ID of the owner&gt; &lt;Base64&gt;   →   ok &lt;Base64&gt;
 * </pre>
 *
 * <p>Tested with a stand-in, and not yet with AWS.
 */
public class KmsSecretBox implements SecretBox {

  /** As in infra/server/units/filesacross-kms.socket. */
  public static final Path SOCKET = Path.of("/run/filesacross-kms.sock");

  private static final Pattern ANSWER = Pattern.compile("ok ([\\w+/]+={0,2})\n");
  private static final int LONGEST_ANSWER = 10_000;

  /** Fewer than MaxConnections of the socket, which drops the others. Here they wait. */
  private static final int AT_ONCE = 3;

  private final Semaphore places = new Semaphore(AT_ONCE, true);
  private final Path socket;

  private final Duration longestWait;

  /**
   * Always the whole time, however long the wait for a place was. It is longer than RuntimeMaxSec
   * in filesacross-kms@.service, so a place is never free while its connection is still open there.
   */
  private final Duration longestAnswer;

  public KmsSecretBox(Path socket) {
    this(socket, Duration.ofSeconds(3), Duration.ofSeconds(8));
  }

  /**
   * @param longestWait for a place
   */
  KmsSecretBox(Path socket, Duration longestWait, Duration longestAnswer) {
    this.socket = socket;
    this.longestWait = longestWait;
    this.longestAnswer = longestAnswer;
  }

  @Override
  public byte[] close(byte[] secret, UUID owner) {
    return ask("encrypt", owner, secret);
  }

  @Override
  public byte[] open(byte[] closed, UUID owner) {
    return ask("decrypt", owner, closed);
  }

  private byte[] ask(String what, UUID owner, byte[] content) {
    var question = "%s %s %s\n".formatted(what, owner, Base64.getEncoder().encodeToString(content));
    var answer = ANSWER.matcher(answerTo(question));
    if (!answer.matches()) {
      throw new TemporarilyUnavailableException("The encryption service could not " + what);
    }
    return Base64.getDecoder().decode(answer.group(1));
  }

  private String answerTo(String question) {
    try {
      if (!places.tryAcquire(longestWait.toNanos(), TimeUnit.NANOSECONDS)) {
        throw new TemporarilyUnavailableException(
            "Too many are waiting for the encryption service");
      }
      try {
        return askInTime(question);
      } finally {
        places.release();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new TemporarilyUnavailableException("Interrupted while encrypting", e);
    }
  }

  private String askInTime(String question) throws InterruptedException {
    var answer = new CompletableFuture<String>();
    try (var channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
      // Such a connection has no time limit of its own. Closing it ends the other thread.
      Thread.ofVirtual().start(() -> exchange(channel, socket, question, answer));
      return answer.get(longestAnswer.toNanos(), TimeUnit.NANOSECONDS);
    } catch (IOException | ExecutionException | TimeoutException e) {
      throw new TemporarilyUnavailableException("The encryption service doesn't answer", e);
    }
  }

  private static void exchange(
      SocketChannel channel, Path socket, String question, CompletableFuture<String> answer) {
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
