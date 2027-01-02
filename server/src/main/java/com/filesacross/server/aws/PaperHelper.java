package com.filesacross.server.aws;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.ScanStore;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Scans of forms on paper, through infra/server/bin/paper-one. One line goes there:
 *
 * <pre>
 *   sum &lt;name&gt; &lt;tag&gt;                         →   ok &lt;size&gt; &lt;sum&gt;, or missing
 *   keep &lt;name&gt; &lt;tag&gt; &lt;new name&gt; &lt;size&gt; &lt;sum&gt;   →   ok
 *   give incoming &lt;name&gt; &lt;tag&gt; &lt;most&gt;         →   ok &lt;size&gt;, and then so many bytes, or missing
 *   give evidence &lt;name&gt; &lt;sum&gt; &lt;size&gt;         →   the same, or changed
 * </pre>
 *
 * <p>Every other answer means that nobody knows.
 */
public class PaperHelper implements ScanStore {

  private static final Pattern SUM = Pattern.compile("ok ([1-9][0-9]{0,8}) ([0-9a-f]{64})\n");

  /** Asks one question, and gives the content that comes after the first line of the answer. */
  @FunctionalInterface
  public interface Giving {

    /**
     * @param most bytes that come after that line. The more, the longer it can take
     * @param ended as in {@link ScanStore#arrived}
     * @return nothing when the first line says "missing" or "changed"
     */
    Optional<Content> ask(String question, int most, Runnable ended);
  }

  private final UploadHelper.Way copies;
  private final Giving giving;

  /**
   * @param copies has a place of its own, so that whoever reads slowly never holds up somebody who
   *     confirms
   */
  public PaperHelper(UploadHelper.Way copies, Giving giving) {
    this.copies = copies;
    this.giving = giving;
  }

  @Override
  public Optional<Sum> sum(UUID name, String tag) {
    var answer = copies.ask("sum %s %s".formatted(name, tag));
    if (answer.equals("missing\n")) {
      return Optional.empty();
    }
    var sum = SUM.matcher(answer);
    if (!sum.matches()) {
      throw new TemporarilyUnavailableException("A scan could not be read");
    }
    return Optional.of(
        new Sum(HexFormat.of().parseHex(sum.group(2)), Integer.parseInt(sum.group(1))));
  }

  @Override
  public void keep(UUID name, String tag, UUID copy, Sum sum) {
    var question = "keep %s %s %s %d %s".formatted(name, tag, copy, sum.size(), hex(sum));
    if (!copies.ask(question).equals("ok\n")) {
      throw new TemporarilyUnavailableException("A scan could not be kept");
    }
  }

  @Override
  public Optional<Content> arrived(UUID name, String tag, int most, Runnable ended) {
    return giving.ask("give incoming %s %s %d".formatted(name, tag, most), most, ended);
  }

  @Override
  public Optional<Content> kept(UUID copy, Sum sum, Runnable ended) {
    return giving.ask(
        "give evidence %s %s %d".formatted(copy, hex(sum), sum.size()), sum.size(), ended);
  }

  private static String hex(Sum sum) {
    return HexFormat.of().formatHex(sum.hash());
  }
}
