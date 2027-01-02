package com.filesacross.server.aws;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.ScanStore.Content;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * What a program gives after a first line with its size. Nothing of it is kept in memory.
 *
 * @param end closes the way to the program, and frees its place. It is safe to repeat
 */
public record GivenContent(int size, InputStream stream, Runnable end) implements Content {

  private static final int LONGEST_LINE = 100;

  private static final Pattern OK = Pattern.compile("ok ([1-9][0-9]{0,8})");

  /**
   * Reads the first line.
   *
   * @return nothing when it says that there is no such file, or another one
   */
  public static Optional<Content> read(InputStream answer, Runnable end) throws IOException {
    var line = new ByteArrayOutputStream();
    int one;
    while ((one = answer.read()) != '\n') {
      if (one < 0 || line.size() == LONGEST_LINE) {
        throw new IOException("The program gave no answer");
      }
      line.write(one);
    }
    var said = line.toString(StandardCharsets.US_ASCII);
    if (said.equals("missing") || said.equals("changed")) {
      return Optional.empty();
    }
    var size = OK.matcher(said);
    if (!size.matches()) {
      throw new TemporarilyUnavailableException("A scan could not be given");
    }
    return Optional.of(new GivenContent(Integer.parseInt(size.group(1)), answer, end));
  }

  @Override
  public void close() {
    end.run();
  }
}
