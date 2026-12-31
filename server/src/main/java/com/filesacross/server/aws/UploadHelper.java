package com.filesacross.server.aws;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.UploadStore;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Speaks to infra/server/bin/upload-one, the only program that reaches the store of incoming files
 * and holds its keys. How the question gets there is another matter: {@link S3UploadStore} asks
 * through a socket, and development starts the same program itself.
 *
 * <p>The questions and answers are described in that program. Whatever isn't one of them means that
 * nobody knows. No question or answer is ever in a message of ours, because both hold secrets.
 */
public class UploadHelper implements UploadStore {

  /** Gives the whole answer to one question. */
  @FunctionalInterface
  public interface Way {
    String ask(String question);
  }

  private static final Pattern STARTED = Pattern.compile("ok ([A-Za-z0-9._~=+/-]{1,1024})");
  private static final Pattern SIGNED = Pattern.compile("ok (https?://[\\x21-\\x7e]{1,6000})");
  private static final Pattern LISTED = Pattern.compile("ok (\\d{1,4})");
  private static final Pattern PART =
      Pattern.compile("(\\d{1,5}) (\\d{1,9}) ([A-Za-z0-9-]{1,100}) ([0-9a-f]{64})");
  private static final Pattern FOUND = Pattern.compile("ok (\\d{1,13}) ([A-Za-z0-9-]{1,100})");
  private static final String MISSING = "missing";
  private static final String OK = "ok";

  private final Way way;

  public UploadHelper(Way way) {
    this.way = way;
  }

  @Override
  public String start(UUID name) {
    var answer = STARTED.matcher(ask("start " + name));
    if (!answer.matches()) {
      throw failed("start an upload");
    }
    return answer.group(1);
  }

  @Override
  public String sign(UUID name, String upload, int number, int length, byte[] checksum) {
    var answer =
        SIGNED.matcher(
            ask(
                "sign %s %s %d %d %s"
                    .formatted(name, upload, number, length, HexFormat.of().formatHex(checksum))));
    if (!answer.matches()) {
      throw failed("sign a part");
    }
    return answer.group(1);
  }

  @Override
  public Optional<List<StoredPart>> parts(UUID name, String upload) {
    var lines = ask("list " + name + " " + upload).split("\n");
    if (lines[0].equals(MISSING)) {
      return Optional.empty();
    }
    var count = LISTED.matcher(lines[0]);
    // An answer that was cut off must never look like fewer parts.
    if (!count.matches() || Integer.parseInt(count.group(1)) != lines.length - 1) {
      throw failed("list the parts of an upload");
    }
    var parts = new ArrayList<StoredPart>();
    for (var at = 1; at < lines.length; at++) {
      var part = PART.matcher(lines[at]);
      if (!part.matches()) {
        throw failed("list the parts of an upload");
      }
      parts.add(
          new StoredPart(
              Integer.parseInt(part.group(1)),
              Long.parseLong(part.group(2)),
              part.group(3),
              HexFormat.of().parseHex(part.group(4))));
    }
    return Optional.of(parts);
  }

  @Override
  public boolean complete(UUID name, String upload, List<StoredPart> parts) {
    var question = new StringBuilder("complete %s %s %d".formatted(name, upload, parts.size()));
    for (var part : parts) {
      question.append(
          "\n%d %s %s"
              .formatted(part.number(), part.tag(), HexFormat.of().formatHex(part.checksum())));
    }
    return switch (ask(question.toString())) {
      case OK -> true;
      case MISSING -> false;
      default -> throw failed("complete an upload");
    };
  }

  @Override
  public Optional<StoredFile> find(UUID name) {
    var line = ask("find " + name);
    if (line.equals(MISSING)) {
      return Optional.empty();
    }
    var found = FOUND.matcher(line);
    if (!found.matches()) {
      throw failed("find a file");
    }
    return Optional.of(new StoredFile(Long.parseLong(found.group(1)), found.group(2)));
  }

  @Override
  public void cancel(UUID name, String upload) {
    if (!ask("cancel " + name + (upload == null ? "" : " " + upload)).equals(OK)) {
      throw failed("remove an upload");
    }
  }

  private String ask(String question) {
    var answer = way.ask(question);
    // Every whole answer ends with the end of a line.
    if (!answer.endsWith("\n")) {
      throw failed("answer");
    }
    return answer.substring(0, answer.length() - 1);
  }

  private static TemporarilyUnavailableException failed(String what) {
    return new TemporarilyUnavailableException("The upload store could not " + what);
  }
}
