package com.filesacross.server.aws;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.Compared;
import com.filesacross.core.files.FileCheck;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.Wanted;
import com.filesacross.core.log.ErrorSummary;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jboss.logging.Logger;

/**
 * Has one program write a file into an empty folder, and then another one look into it. The first
 * reaches the store and knows nothing about files. The second opens the file, and has no network,
 * no key and no settings ({@code CheckProgram} in the module transfers).
 *
 * <pre>
 *   fetch &lt;name&gt; &lt;tag&gt; &lt;size&gt; &lt;room&gt;   →   ok, no-room, missing, wrong, late or failed
 *   empty                              →   ok
 * </pre>
 *
 * <p>A file could make the second program say anything, so each word of it is checked here again.
 */
public class CheckHelper implements FileCheck {

  /** As in infra/server/units/filesacross-fetch.socket and filesacross-check.socket. */
  public static final Path FETCH_SOCKET = Path.of("/run/filesacross-fetch.sock");

  public static final Path CHECK_SOCKET = Path.of("/run/filesacross-check.sock");

  /** Longer than RuntimeMaxSec in filesacross-fetch@.service. */
  private static final Duration LONGEST_FETCH = Duration.ofSeconds(310);

  /** Longer than RuntimeMaxSec in filesacross-check@.service, which is above every CHECK_TIME. */
  private static final Duration LONGEST_CHECK = Duration.ofSeconds(640);

  private static final Duration LONGEST_WAIT = Duration.ofSeconds(3);

  /** A name can have 200 characters of up to 4 bytes. */
  private static final Pattern REFUSED =
      Pattern.compile("REFUSED ([A-Z_]{1,20})(?: ([A-Za-z0-9+/]{1,1068}={0,2}))?\n");

  /** Its first word. What ends before it says nothing about the file. */
  private static final String STARTED = "STARTED\n";

  private static final Logger LOG = Logger.getLogger(CheckHelper.class);

  private final UploadHelper.Way fetch;
  private final UploadHelper.Way check;

  public CheckHelper(Path fetchSocket, Path checkSocket) {
    this(
        new HelperSocket(fetchSocket, "fetching of files", 1, LONGEST_WAIT, LONGEST_FETCH)::ask,
        new HelperSocket(checkSocket, "check of files", 1, LONGEST_WAIT, LONGEST_CHECK)::ask);
  }

  public CheckHelper(UploadHelper.Way fetch, UploadHelper.Way check) {
    this.fetch = fetch;
    this.check = check;
  }

  @Override
  public Duration longest() {
    return LONGEST_WAIT.multipliedBy(2).plus(LONGEST_FETCH).plus(LONGEST_CHECK);
  }

  @Override
  public Answer look(Question question) {
    try {
      var fetched =
          fetch.ask(
              "fetch %s %s %d %d"
                  .formatted(
                      question.storedName(),
                      question.tag(),
                      question.size(),
                      question.unpackedSize()));
      switch (fetched) {
        case "ok\n" -> {
          // It lies there now.
        }
        // These are about this one file, so it won't wait for ever.
        case "missing\n", "wrong\n", "late\n" -> {
          LOG.warnf("A file could not be fetched for its check: it is %s", fetched.strip());
          return new Answer.Nothing();
        }
        case "no-room\n" -> {
          LOG.warn("A file could not be fetched for its check: there is no room");
          return new Answer.NoRoom();
        }
        default -> {
          LOG.warn("A file could not be fetched for its check: the store or its program failed");
          return new Answer.NotNow();
        }
      }
    } catch (HelperMissingException e) {
      LOG.errorf("A file could not be fetched for its check: %s", ErrorSummary.of(e));
      return new Answer.NotNow();
    }
    try {
      return read(
          check.ask(
              "%s %s %s %d %d %d %d %d %d %d %s"
                  .formatted(
                      question.storedName(),
                      question.kind(),
                      question.inside().stream().map(Enum::name).collect(Collectors.joining(",")),
                      question.unpackedSize(),
                      question.unpackedFiles(),
                      question.unpackedLevels(),
                      question.time().toSeconds(),
                      question.searchedPages(),
                      question.searchedLetters(),
                      question.dots(),
                      person(question.wanted()))),
          question.wanted() != null);
    } catch (HelperMissingException e) {
      LOG.errorf("The check of files didn't start: %s", ErrorSummary.of(e));
      // Whoever fetches the next file empties the folder too, and so does the start of the
      // computer.
      endAll();
      return new Answer.NotNow();
    }
  }

  /**
   * With letters that the socket carries. The program hears of a person only here: others can read
   * how a program was started, and what its files are called.
   */
  private static String person(Wanted wanted) {
    return wanted == null
        ? "- - -"
        : coded(wanted.name()) + " " + coded(wanted.previous()) + " " + wanted.birth();
  }

  private static String coded(String name) {
    return name == null || name.isEmpty()
        ? "-"
        : Base64.getEncoder().encodeToString(name.getBytes(StandardCharsets.UTF_8));
  }

  /** Before it empties the folder, systemd ends every check (filesacross-fetch@.service). */
  @Override
  public boolean endAll() {
    try {
      return fetch.ask("empty").equals("ok\n");
    } catch (TemporarilyUnavailableException e) {
      LOG.errorf("The folder of the check could not be emptied: %s", ErrorSummary.of(e));
      return false;
    }
  }

  /**
   * @param isCompared whether it was asked to compare. Then it must say what came of it, and
   *     otherwise it can't say anything about that
   */
  static Answer read(String all, boolean isCompared) {
    if (!all.startsWith(STARTED)) {
      // Whoever opened a file has said this before.
      LOG.error("The check of files didn't start");
      return new Answer.NotNow();
    }
    var said = all.substring(STARTED.length());
    if (!isCompared && said.equals("PASSED\n")) {
      return new Answer.Passed(null);
    }
    if (isCompared) {
      for (var compared : Compared.values()) {
        if (said.equals("PASSED " + compared + "\n")) {
          return new Answer.Passed(compared);
        }
      }
    }
    if (said.equals("TIME_OVER\n")) {
      return new Answer.TimeOver();
    }
    var refused = REFUSED.matcher(said);
    if (!refused.matches()) {
      return new Answer.Nothing();
    }
    var why = why(refused.group(1));
    if (why.isEmpty() || why.get().isAboutAnother() && (!isCompared || refused.group(2) != null)) {
      // The name of a file about somebody else can be their name, so it never comes along.
      return new Answer.Nothing();
    }
    if (refused.group(2) == null) {
      return new Answer.Refused(why.get(), null);
    }
    try {
      var inner =
          StandardCharsets.UTF_8
              .newDecoder()
              .decode(ByteBuffer.wrap(Base64.getDecoder().decode(refused.group(2))));
      return new Answer.Refused(why.get(), inner.toString());
    } catch (IllegalArgumentException | CharacterCodingException _) {
      return new Answer.Nothing();
    }
  }

  /** Never what only the scanner or a person can say. */
  private static Optional<RefusedWhy> why(String word) {
    for (var why : RefusedWhy.values()) {
      if (why.isOfOurCheck() && why.name().equals(word)) {
        return Optional.of(why);
      }
    }
    return Optional.empty();
  }
}
