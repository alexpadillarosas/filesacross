package com.filesacross.server.aws;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.FilePurpose.Place;
import com.filesacross.core.files.FileStore;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Files in Amazon S3. As {@link KmsSecretBox}, it asks a small program on the same computer:
 * infra/server/bin/file-one. One line goes there, and after "add" the file itself:
 *
 * <pre>
 *   add evidence &lt;name&gt; &lt;size&gt;    →   ok
 *   read evidence &lt;name&gt; &lt;most&gt;   →   ok &lt;size&gt;, and then so many bytes, or missing
 *   lock evidence &lt;name&gt;          →   ok
 *   remove evidence &lt;name&gt;        →   ok
 * </pre>
 *
 * <p>Every other answer means that nobody knows. Tested with a stand-in, and not yet with AWS.
 */
public class S3FileStore implements FileStore {

  /** As in infra/server/units/filesacross-files.socket. */
  public static final Path SOCKET = Path.of("/run/filesacross-files.sock");

  /** One fewer than MaxConnections of the socket. */
  private static final int AT_ONCE = 3;

  /** Longer than any first line of an answer. */
  private static final int LONGEST_LINE = 100;

  private static final Pattern READ = Pattern.compile("ok (\\d{1,9})");

  private final HelperSocket service;

  /** The answer may take longer than RuntimeMaxSec in filesacross-files@.service. */
  public S3FileStore(Path socket) {
    this(socket, Duration.ofSeconds(3), Duration.ofSeconds(12));
  }

  S3FileStore(Path socket, Duration longestWait, Duration longestAnswer) {
    service = new HelperSocket(socket, "file store", AT_ONCE, longestWait, longestAnswer);
  }

  @Override
  public void add(Place place, UUID name, byte[] content) {
    var line = line("add", place, name) + " " + content.length + "\n";
    var question =
        ByteBuffer.allocate(line.length() + content.length)
            .put(line.getBytes(StandardCharsets.US_ASCII))
            .put(content)
            .array();
    onlyOk(service.ask(question, LONGEST_LINE), "add a file");
  }

  @Override
  public Optional<byte[]> read(Place place, UUID name, int most) {
    var question = line("read", place, name) + " " + most + "\n";
    // One byte more than wanted says that the file is longer.
    var answer = service.ask(question.getBytes(StandardCharsets.US_ASCII), LONGEST_LINE + most + 1);
    var end = 0;
    while (end < answer.length && answer[end] != '\n') {
      end++;
    }
    var line = new String(answer, 0, end, StandardCharsets.US_ASCII);
    if (line.equals("missing")) {
      return Optional.empty();
    }
    var size = READ.matcher(line);
    // An answer that was cut off must never look like a file that somebody changed.
    if (!size.matches() || answer.length - end - 1 != Integer.parseInt(size.group(1))) {
      throw new TemporarilyUnavailableException("The file store could not read a file");
    }
    return Optional.of(Arrays.copyOfRange(answer, end + 1, answer.length));
  }

  /** For how long, the program decides itself: for as many days as {@link #LOCKED}. */
  @Override
  public void lock(Place place, UUID name) {
    var question = line("lock", place, name) + "\n";
    onlyOk(service.ask(question.getBytes(StandardCharsets.US_ASCII), LONGEST_LINE), "lock a file");
  }

  @Override
  public void remove(Place place, UUID name) {
    var question = line("remove", place, name) + "\n";
    onlyOk(
        service.ask(question.getBytes(StandardCharsets.US_ASCII), LONGEST_LINE), "remove a file");
  }

  private static String line(String what, Place place, UUID name) {
    return "%s %s %s".formatted(what, place.name().toLowerCase(Locale.ROOT), name);
  }

  private static void onlyOk(byte[] answer, String what) {
    if (!new String(answer, StandardCharsets.US_ASCII).equals("ok\n")) {
      throw new TemporarilyUnavailableException("The file store could not " + what);
    }
  }
}
