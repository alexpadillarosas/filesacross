package com.filesacross.server.aws;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.RecordStore;
import com.filesacross.server.aws.UploadHelper.Way;
import java.time.Duration;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Speaks to infra/server/bin/record-one, the only program that reaches the store of the Records. As
 * with {@link UploadHelper}, how the question gets there is another matter.
 *
 * <pre>
 *   copy &lt;name&gt; &lt;tag&gt; &lt;size&gt;   →   ok, changed, missing or failed
 *   find &lt;name&gt;                →   found &lt;size&gt;, missing or failed
 *   remove &lt;name&gt;              →   ok or failed
 * </pre>
 *
 * <p>Whatever isn't one of these means that nobody knows.
 */
public class RecordHelper implements RecordStore {

  private static final Pattern FOUND = Pattern.compile("found (0|[1-9][0-9]{0,12})\n");

  private final Way copies;
  private final Way removals;
  private final Duration longest;

  /**
   * @param removals has a place of its own, so that a long copy never holds up what must go. The
   *     question before it is asked there, too
   * @param longest that either of them takes
   */
  public RecordHelper(Way copies, Way removals, Duration longest) {
    this.copies = copies;
    this.removals = removals;
    this.longest = longest;
  }

  @Override
  public Copied copy(UUID name, String tag, long size) {
    return switch (copies.ask(
        String.join(" ", "copy", name.toString(), tag, Long.toString(size)))) {
      case "ok\n" -> Copied.YES;
      case "changed\n" -> Copied.CHANGED;
      case "missing\n" -> Copied.GONE;
      default ->
          throw new TemporarilyUnavailableException("The store of the Records could not copy");
    };
  }

  @Override
  public OptionalLong find(UUID name) {
    var answer = removals.ask("find " + name);
    if (answer.equals("missing\n")) {
      return OptionalLong.empty();
    }
    var found = FOUND.matcher(answer);
    if (!found.matches()) {
      throw new TemporarilyUnavailableException("The store of the Records could not look");
    }
    return OptionalLong.of(Long.parseLong(found.group(1)));
  }

  @Override
  public void remove(UUID name) {
    if (!removals.ask("remove " + name).equals("ok\n")) {
      throw new TemporarilyUnavailableException("The store of the Records could not remove");
    }
  }

  @Override
  public Duration longest() {
    return longest;
  }
}
