package com.filesacross.server.aws;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.email.EmailRefusedException;
import com.filesacross.core.email.EmailSender;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Sends with Amazon SES. This server has no network, on purpose. So it asks a small program on the
 * same computer, infra/server/bin/email-one, which adds our address itself and can send from no
 * other one:
 *
 * <pre>
 *   send &lt;address&gt; &lt;subject&gt; &lt;text&gt; [&lt;name of the sender&gt; &lt;address for replies&gt;], each as Base64
 *     →   ok &lt;message ID&gt;
 *     →   refused   when SES will never accept this email
 *     →   failed    after anything else
 * </pre>
 *
 * <p>With a sender, the program also makes the HTML part of it.
 *
 * <p>Tested with the real AWS command and a stand-in for SES, and not yet with AWS itself.
 */
public class SesEmailSender implements EmailSender {

  /** As in infra/server/units/filesacross-email.socket. */
  public static final Path SOCKET = Path.of("/run/filesacross-email.sock");

  private static final Pattern ANSWER = Pattern.compile("ok ([\\w.@-]{1,200})\n");

  private final HelperSocket service;

  public SesEmailSender(Path socket) {
    this(emailService(socket, Duration.ofSeconds(18)));
  }

  SesEmailSender(HelperSocket service) {
    this.service = service;
  }

  /**
   * For one caller at a time: there is only one worker.
   *
   * @param longestAnswer longer than RuntimeMaxSec in filesacross-email@.service
   */
  static HelperSocket emailService(Path socket, Duration longestAnswer) {
    return new HelperSocket(socket, "email service", 1, Duration.ofSeconds(3), longestAnswer);
  }

  @Override
  public String send(Email email) {
    var question =
        Stream.concat(
                Stream.of(email.to(), email.subject(), email.text()),
                Stream.ofNullable(email.sender())
                    .flatMap(sender -> Stream.of(sender.name(), sender.replyTo())))
            .map(part -> Base64.getEncoder().encodeToString(part.getBytes(StandardCharsets.UTF_8)))
            .collect(Collectors.joining(" ", "send ", ""));
    var answer = service.ask(question);
    if (answer.equals("refused\n")) {
      throw new EmailRefusedException("Amazon SES doesn't accept this email");
    }
    var sent = ANSWER.matcher(answer);
    if (!sent.matches()) {
      throw new TemporarilyUnavailableException("The email service could not send");
    }
    return sent.group(1);
  }
}
