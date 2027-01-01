package com.filesacross.server.aws;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.ScanResults;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jboss.logging.Logger;

/**
 * Reads what the virus scanner of AWS says about incoming files, and asks for new scans. The
 * program behind filesacross-scans.socket does both, and it describes the questions and answers:
 *
 * <pre>
 *   next             →   for what this can't use "unknown &lt;receipt&gt;" or "unusable &lt;problem&gt; &lt;receipt&gt;",
 *                        a line "&lt;name&gt; &lt;tag&gt; &lt;status&gt; &lt;result&gt; &lt;reasons&gt; &lt;receipt&gt;" for each, then "ok"
 *   done &lt;receipt&gt;   →   ok
 *   scan &lt;name&gt;      →   ok
 * </pre>
 *
 * <p>What the words mean is decided in the core, and nowhere here. Tested with the real AWS command
 * and a stand-in for AWS, and not yet with AWS itself.
 */
public class ScanHelper implements ScanResults {

  /** As in infra/server/units/filesacross-scans.socket. */
  public static final Path SOCKET = Path.of("/run/filesacross-scans.sock");

  /** One fewer than MaxConnections of the socket. */
  private static final int AT_ONCE = 1;

  private static final Duration LONGEST_WAIT = Duration.ofSeconds(3);

  /** Longer than RuntimeMaxSec in filesacross-scans@.service. */
  private static final Duration LONGEST_ANSWER = Duration.ofSeconds(18);

  /** Of one question, with the wait for a place. */
  public static final Duration LONGEST_QUESTION = LONGEST_WAIT.plus(LONGEST_ANSWER);

  private static final String WORD = "[A-Za-z_]{1,60}";

  private static final Pattern RESULT =
      Pattern.compile(
          "([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}) ([A-Za-z0-9-]{1,100}) (%s) (%s) (-|%s(?:,%s){0,19}) ([A-Za-z0-9+/=]{1,2000})"
              .formatted(WORD, WORD, WORD, WORD));

  /**
   * About something that never was one of our files, such as the one with which AWS tries itself.
   */
  private static final Pattern NOTHING = Pattern.compile("unknown ([A-Za-z0-9+/=]{1,2000})");

  /**
   * About one of our files, in a form that the program doesn't know. It isn't removed, so after
   * some hours it lies in the queue of unused results, where somebody can look at it.
   */
  private static final Pattern UNUSABLE =
      Pattern.compile("unusable (tag|word|form|too-many-reasons) [A-Za-z0-9+/=]{1,2000}");

  private static final Logger LOG = Logger.getLogger(ScanHelper.class);

  private final UploadHelper.Way way;

  public ScanHelper(Path socket) {
    this(new HelperSocket(socket, "virus scanner", AT_ONCE, LONGEST_WAIT, LONGEST_ANSWER)::ask);
  }

  ScanHelper(UploadHelper.Way way) {
    this.way = way;
  }

  @Override
  public List<Result> next() {
    var lines = ask("next").lines().toList();
    var results = new ArrayList<Result>();
    for (var line : lines.subList(0, lines.size() - 1)) {
      var unknown = NOTHING.matcher(line);
      if (unknown.matches()) {
        ask("done " + unknown.group(1));
        continue;
      }
      var unusable = UNUSABLE.matcher(line);
      if (unusable.matches()) {
        LOG.errorf("A result of the virus scanner has an unknown %s", unusable.group(1));
        continue;
      }
      var result = RESULT.matcher(line);
      if (!result.matches()) {
        throw new TemporarilyUnavailableException("The virus scanner gave an unknown answer");
      }
      results.add(
          new Result(
              UUID.fromString(result.group(1)),
              result.group(2),
              result.group(3),
              result.group(4),
              result.group(5).equals("-") ? List.of() : List.of(result.group(5).split(",")),
              result.group(6)));
    }
    return results;
  }

  @Override
  public void remove(Result result) {
    ask("done " + result.receipt());
  }

  @Override
  public void scanAgain(UUID storedName) {
    ask("scan " + storedName);
  }

  private String ask(String question) {
    var answer = way.ask(question);
    if (!answer.equals("ok\n") && !answer.endsWith("\nok\n")) {
      throw new TemporarilyUnavailableException("The virus scanner could not be asked");
    }
    return answer;
  }
}
