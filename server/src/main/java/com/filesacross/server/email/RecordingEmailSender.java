package com.filesacross.server.email;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.email.EmailSender;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/**
 * Sends nothing. It writes each email to a file, for development and for every automatic test
 * (Q-13). Production doesn't start with it.
 */
public class RecordingEmailSender implements EmailSender {

  private final Path folder;

  public RecordingEmailSender(Path folder) {
    this.folder = folder;
  }

  @Override
  public String send(Email email) {
    var id = "recorded-" + UUID.randomUUID();
    var content =
        "From: %s\nTo: %s\nSubject: %s\n%s\n%s"
            .formatted(
                email.from(),
                email.to(),
                email.subject(),
                email.sender() == null
                    ? ""
                    : "Sender: %s\nReply-To: %s\n"
                        .formatted(email.sender().name(), email.sender().replyTo()),
                email.text());
    try {
      Files.createDirectories(folder);
      // Under another name first, so that nobody reads half of it.
      var unfinished = Files.writeString(folder.resolve(id), content);
      Files.move(unfinished, folder.resolve(id + ".txt"), StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      throw new TemporarilyUnavailableException("The email could not be recorded", e);
    }
    return id;
  }
}
