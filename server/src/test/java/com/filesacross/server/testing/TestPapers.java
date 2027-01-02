package com.filesacross.server.testing;

import static com.filesacross.server.testing.TestUploads.sha256;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.FilePurpose.Place;
import com.filesacross.core.files.FileStore;
import com.filesacross.core.files.ScanStore;
import jakarta.annotation.Priority;
import jakarta.enterprise.inject.Alternative;
import jakarta.inject.Singleton;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Takes the place of the program that reads the scans of forms on paper, and keeps one. Whether a
 * scan is there, and which one, {@link TestUploads} says. What stays goes where Signed Forms lie in
 * all tests: {@link StoredFiles}.
 */
@Alternative
@Priority(1)
@Singleton
public class TestPapers implements ScanStore {

  /** What it is asked. */
  public enum Question {
    SUM,
    KEEP,
    ARRIVED,
    KEPT
  }

  private final TestUploads uploads;
  private final FileStore files;
  private final Map<UUID, byte[]> contents = new ConcurrentHashMap<>();
  private final Map<Question, Runnable> before = new ConcurrentHashMap<>();
  private final Map<Question, Runnable> after = new ConcurrentHashMap<>();
  private final List<Question> asked = new ArrayList<>();
  private final List<Given> open = new ArrayList<>();
  private volatile boolean isDown;

  public TestPapers(TestUploads uploads, FileStore files) {
    this.uploads = uploads;
    this.files = files;
  }

  /** It answers again. Whatever somebody still reads is over. */
  public void clear() {
    List.copyOf(opened()).forEach(Given::close);
    contents.clear();
    before.clear();
    after.clear();
    synchronized (this) {
      asked.clear();
    }
    isDown = false;
  }

  /** What a browser sent under this name. */
  void arrive(UUID name, byte[] content) {
    contents.put(name, content);
  }

  public void goDown() {
    isDown = true;
  }

  public void comeBack() {
    isDown = false;
  }

  /** Once, just before it answers this. */
  public void before(Question question, Runnable work) {
    before.put(question, work);
  }

  /** Once, when it is done, and before anybody hears of it. */
  public void after(Question question, Runnable work) {
    after.put(question, work);
  }

  public synchronized List<Question> asked() {
    return List.copyOf(asked);
  }

  /** What was given out, and nobody has closed. */
  public synchronized List<Given> opened() {
    return List.copyOf(open);
  }

  @Override
  public Optional<Sum> sum(UUID name, String tag) {
    return answer(
        Question.SUM,
        () -> arrivedAs(name, tag).map(content -> new Sum(sha256(content), content.length)));
  }

  @Override
  public void keep(UUID name, String tag, UUID copy, Sum sum) {
    answer(
        Question.KEEP,
        () -> {
          var content = arrivedAs(name, tag).orElseThrow(TestPapers::failed);
          if (!Arrays.equals(sha256(content), sum.hash())) {
            throw failed();
          }
          files.add(Place.EVIDENCE, copy, content);
          return true;
        });
  }

  @Override
  public Optional<Content> arrived(UUID name, String tag, int most, Runnable ended) {
    return answer(
        Question.ARRIVED,
        () ->
            arrivedAs(name, tag)
                .filter(content -> content.length <= most)
                .map(content -> give(content, ended)));
  }

  @Override
  public Optional<Content> kept(UUID copy, Sum sum, Runnable ended) {
    return answer(
        Question.KEPT,
        () ->
            files
                .read(Place.EVIDENCE, copy, sum.size())
                .filter(content -> Arrays.equals(sha256(content), sum.hash()))
                .map(content -> give(content, ended)));
  }

  private Optional<byte[]> arrivedAs(UUID name, String tag) {
    return uploads.lying(name).filter(file -> file.tag().equals(tag)).map(_ -> contents.get(name));
  }

  private static TemporarilyUnavailableException failed() {
    return new TemporarilyUnavailableException("A scan can't be kept");
  }

  private synchronized Content give(byte[] content, Runnable ended) {
    var given = new Given(content, ended);
    open.add(given);
    return given;
  }

  private <T> T answer(Question question, Supplier<T> work) {
    synchronized (this) {
      asked.add(question);
    }
    run(before.remove(question));
    if (isDown) {
      throw new TemporarilyUnavailableException("The store of the scans doesn't answer");
    }
    var answer = work.get();
    run(after.remove(question));
    return answer;
  }

  private static void run(Runnable work) {
    if (work != null) {
      work.run();
    }
  }

  /** One that goes out. */
  public final class Given implements Content {

    private final byte[] content;
    private final Runnable ended;

    private Given(byte[] content, Runnable ended) {
      this.content = content;
      this.ended = ended;
    }

    @Override
    public int size() {
      return content.length;
    }

    @Override
    public InputStream stream() {
      return new ByteArrayInputStream(content);
    }

    @Override
    public void close() {
      synchronized (TestPapers.this) {
        open.remove(this);
      }
      ended.run();
    }
  }
}
