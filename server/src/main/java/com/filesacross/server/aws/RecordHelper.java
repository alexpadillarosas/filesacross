package com.filesacross.server.aws;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.RecordStore;
import com.filesacross.core.files.SavedAs;
import com.filesacross.server.aws.UploadHelper.Way;
import java.time.Duration;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Speaks to infra/server/bin/record-one, which fills and empties the store of the Records, and to
 * infra/server/bin/download-one, which gives out addresses there. No other program reaches it. As
 * with {@link UploadHelper}, how the question gets there is another matter.
 *
 * <pre>
 *   copy &lt;name&gt; &lt;tag&gt; &lt;size&gt;   →   ok, changed, missing or failed
 *   find &lt;name&gt;                →   found &lt;size&gt;, missing or failed
 *   lock &lt;name&gt;                →   ok or failed
 *   remove &lt;name&gt;              →   ok or failed
 *
 *   link &lt;name&gt; &lt;size&gt; &lt;saved as&gt;   →   ok &lt;address&gt;, missing or failed
 * </pre>
 *
 * <p>Whatever isn't one of these means that nobody knows.
 */
public class RecordHelper implements RecordStore {

  private static final Pattern FOUND = Pattern.compile("found (0|[1-9][0-9]{0,12})\n");

  /** An address of a store, which never has anything but these characters. */
  private static final Pattern ADDRESS = Pattern.compile("ok (https?://[A-Za-z0-9.:/?&=%_~-]+)\n");

  private final Way copies;
  private final Way locks;
  private final Way removals;
  private final Way links;
  private final Duration longest;

  /**
   * @param locks has a place of its own, because a file that is blocked must go at once
   * @param removals has a place of its own, so that a long copy never holds up what must go. The
   *     question before it is asked there, too
   * @param links the other program, so that whoever waits for a file never waits for a copy
   * @param longest that any of the first three takes
   */
  public RecordHelper(Way copies, Way locks, Way removals, Way links, Duration longest) {
    this.copies = copies;
    this.locks = locks;
    this.removals = removals;
    this.links = links;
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
  public Optional<Link> link(UUID name, long size, SavedAs savedAs) {
    var answer =
        links.ask(String.join(" ", "link", name.toString(), Long.toString(size), savedAs.name()));
    if (answer.equals("missing\n")) {
      return Optional.empty();
    }
    var given = ADDRESS.matcher(answer);
    if (!given.matches()) {
      // Never with the answer, which can hold an address.
      throw new TemporarilyUnavailableException("The store of the Records gave no address");
    }
    return Optional.of(new Link(given.group(1)));
  }

  @Override
  public void lock(UUID name) {
    if (!locks.ask("lock " + name).equals("ok\n")) {
      throw new TemporarilyUnavailableException("The store of the Records could not block");
    }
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
