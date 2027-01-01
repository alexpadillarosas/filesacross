package com.filesacross.transfers.filecheck;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.LogManager;
import java.util.regex.Pattern;

/**
 * Its own start, without the server. It reads one line and says "STARTED", so that the server can
 * tell a file that ends the program from a program that never began. Then it looks into one file of
 * its folder, and writes one line more: "PASSED", or "REFUSED" with a word of {@link Why} and, when
 * a file inside is the reason, the name of that one in Base64, or "TIME_OVER". Whatever goes wrong
 * with the program itself ends it without that line, and the server tries it again.
 *
 * <p>The line: the name of the file in the folder, its kind, the kinds that can be inside with
 * commas, the most bytes, files and levels, and the most seconds.
 */
public final class CheckProgram {

  private static final int LONGEST_LINE = 300;
  private static final int LONGEST_NAME = 200;

  private static final Pattern UNSEEN = Pattern.compile("[\\p{C}\\p{Z}]+");

  /** No limit that the server can ask for is higher. */
  private static final long MOST_BYTES = 4L << 30;

  private static final int MOST_FILES = 10_000;
  private static final int MOST_LEVELS = 5;
  private static final int MOST_SECONDS = 600;

  private CheckProgram() {}

  /** Where the server hears it. Only one answer is ever given, whoever is first. */
  private record Voice(PrintStream out) {

    void started() {
      out.print("STARTED\n");
      out.flush();
    }

    /** The program ends with it, and whatever a library still does in the background, too. */
    synchronized void end(String answer) {
      out.print(answer + "\n");
      out.flush();
      Runtime.getRuntime().halt(out.checkError() ? 1 : 0);
    }
  }

  /** One file to look into. */
  record Question(String name, Kind kind, Limits limits, int seconds) {

    /**
     * @throws IllegalArgumentException when it is anything else than such a line
     */
    static Question of(String line) {
      var parts = line.split(" ", -1);
      if (parts.length != 7) {
        throw new IllegalArgumentException("Not a question");
      }
      var name = UUID.fromString(parts[0]).toString();
      if (!name.equals(parts[0])) {
        throw new IllegalArgumentException("Not a name");
      }
      var accepted = EnumSet.noneOf(Kind.class);
      Arrays.stream(parts[2].split(",")).map(Kind::valueOf).forEach(accepted::add);
      return new Question(
          name,
          Kind.valueOf(parts[1]),
          new Limits(
              number(parts[3], MOST_BYTES),
              (int) number(parts[4], MOST_FILES),
              (int) number(parts[5], MOST_LEVELS),
              accepted),
          (int) number(parts[6], MOST_SECONDS));
    }

    private static long number(String text, long most) {
      var number = Long.parseLong(text);
      if (number < 1 || number > most) {
        throw new IllegalArgumentException("Not a limit");
      }
      return number;
    }
  }

  /**
   * @param arguments the folder. Nothing else in it is touched but what comes out of the file
   */
  public static void main(String[] arguments) {
    var voice = new Voice(System.out);
    // PDFBox writes what it finds in a file to a log, and nothing of a file may get into one.
    LogManager.getLogManager().reset();
    var nowhere = new PrintStream(OutputStream.nullOutputStream(), false, StandardCharsets.UTF_8);
    System.setOut(nowhere);
    System.setErr(nowhere);
    try {
      var folder = Path.of(arguments[0]);
      var question = Question.of(readLine());
      voice.started();
      endAfter(question.seconds(), voice);
      voice.end(answer(folder, question));
    } catch (Throwable _) {
      Runtime.getRuntime().halt(1);
    }
  }

  private static String readLine() throws IOException {
    var line = new StringBuilder();
    for (var one = System.in.read(); one != '\n'; one = System.in.read()) {
      if (one < 0 || line.length() >= LONGEST_LINE) {
        throw new IOException("Not a line");
      }
      line.append((char) one);
    }
    return line.toString();
  }

  /** Nothing in a file can keep the program longer, wherever it is at that moment. */
  private static void endAfter(int seconds, Voice voice) {
    Thread.ofPlatform()
        .daemon()
        .name("end")
        .start(() -> {
          try {
            TimeUnit.SECONDS.sleep(seconds);
          } catch (InterruptedException _) {
            // It ends then too.
          }
          voice.end("TIME_OVER");
        });
  }

  static String answer(Path folder, Question question) {
    var file = folder.resolve(question.name());
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
      throw new DiskException();
    }
    try {
      new Examination(question.limits(), folder).look(file, question.kind());
      return "PASSED";
    } catch (RefusedException e) {
      var inner = clean(e.inner());
      return "REFUSED "
          + e.why()
          + (inner.isEmpty()
              ? ""
              : " " + Base64.getEncoder().encodeToString(inner.getBytes(StandardCharsets.UTF_8)));
    }
  }

  /** On one line, without anything that nobody can see, and its end when it is too long. */
  private static String clean(String name) {
    if (name == null) {
      return "";
    }
    var seen = UNSEEN.matcher(name).replaceAll(" ").strip();
    var length = seen.codePointCount(0, seen.length());
    return length <= LONGEST_NAME
        ? seen
        : seen.substring(seen.offsetByCodePoints(0, length - LONGEST_NAME)).strip();
  }
}
