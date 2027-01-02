package com.filesacross.server.testing;

import static com.filesacross.server.testing.KnownSecrets.remember;

import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailSender.Sender;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Reads what the shared recording sender wrote (Q-13). No test sends a real email. */
public final class SentEmails {

  public static final String FROM = "no-reply@filesacross.com";

  static final Path FOLDER = OwnFolder.of("test-emails");

  private static final Pattern FILE =
      Pattern.compile(
          "From: (.*)\nTo: (.*)\nSubject: (.*)\n(?:Sender: (.*)\nReply-To: (.*)\n)?\n((?s).*)");
  private static final Pattern TOKEN = Pattern.compile("/(?:(?:join|reset|upload)#|#sign=)(\\S+)");

  private static final Pattern CODE = Pattern.compile("(?m)^Your code is ([0-9]{3} ?[0-9]{3})$");

  private SentEmails() {}

  public static void clear() {
    for (var file : files(FOLDER)) {
      try {
        Files.delete(file);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
  }

  public static List<Email> all() {
    return in(FOLDER);
  }

  /**
   * @param isWanted asked with the ID that the outbox has of it
   */
  static List<Email> only(Predicate<String> isWanted) {
    return files(FOLDER).stream()
        .filter(file -> isWanted.test(idOf(file)))
        .map(SentEmails::read)
        .toList();
  }

  /** As if these had never been recorded. */
  static void remove(Predicate<String> isMeant) {
    for (var file : files(FOLDER)) {
      if (isMeant.test(idOf(file))) {
        try {
          Files.delete(file);
        } catch (IOException e) {
          throw new UncheckedIOException(e);
        }
      }
    }
  }

  private static String idOf(Path file) {
    var name = file.getFileName().toString();
    return name.substring(0, name.length() - ".txt".length());
  }

  /** In no order. */
  public static List<Email> in(Path folder) {
    return files(folder).stream().map(SentEmails::read).toList();
  }

  /** The secret part of the link in an invitation, or after a reset. */
  public static String tokenIn(Email email) {
    var link = TOKEN.matcher(email.text());
    if (!link.find()) {
      throw new AssertionError("This email has no link");
    }
    return remember(link.group(1));
  }

  /** The code in an email that confirms an address. */
  public static String codeIn(Email email) {
    var code = CODE.matcher(email.text());
    if (!code.find()) {
      throw new AssertionError("This email has no code");
    }
    return remember(code.group(1));
  }

  private static Email read(Path file) {
    try {
      var parts = FILE.matcher(Files.readString(file));
      if (!parts.matches()) {
        throw new AssertionError("This is no recorded email: " + file);
      }
      var sender = parts.group(4) == null ? null : new Sender(parts.group(4), parts.group(5));
      return new Email(parts.group(1), parts.group(2), parts.group(3), parts.group(6), sender);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static List<Path> files(Path folder) {
    if (!Files.isDirectory(folder)) {
      return List.of();
    }
    try (var files = Files.list(folder)) {
      return files.filter(file -> file.toString().endsWith(".txt")).toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
