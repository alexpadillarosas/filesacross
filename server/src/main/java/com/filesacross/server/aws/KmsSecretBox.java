package com.filesacross.server.aws;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.encryption.SecretBox;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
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

  /** One fewer than MaxConnections of the socket. */
  private static final int AT_ONCE = 3;

  private final HelperSocket service;

  /** The answer may take longer than RuntimeMaxSec in filesacross-kms@.service. */
  public KmsSecretBox(Path socket) {
    this(socket, Duration.ofSeconds(3), Duration.ofSeconds(8));
  }

  KmsSecretBox(Path socket, Duration longestWait, Duration longestAnswer) {
    service = new HelperSocket(socket, "encryption service", AT_ONCE, longestWait, longestAnswer);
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
    var question = "%s %s %s".formatted(what, owner, Base64.getEncoder().encodeToString(content));
    var answer = ANSWER.matcher(service.ask(question));
    if (!answer.matches()) {
      throw new TemporarilyUnavailableException("The encryption service could not " + what);
    }
    return Base64.getDecoder().decode(answer.group(1));
  }
}
