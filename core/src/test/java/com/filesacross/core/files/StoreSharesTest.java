package com.filesacross.core.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.PracticeScope;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** One practice never takes all places of the store of incoming files. */
class StoreSharesTest {

  private static final PracticeScope BUSY =
      PracticeScope.of(UUID.fromString("0197e000-0000-7000-8000-000000000001"));
  private static final PracticeScope OTHER =
      PracticeScope.of(UUID.fromString("0197e000-0000-7000-8000-000000000002"));

  private final CountDownLatch waiting = new CountDownLatch(2);
  private final CountDownLatch end = new CountDownLatch(1);
  private final IncomingFiles files = new IncomingFiles(new SlowStore(), null, Clock.systemUTC());

  /** Answers nothing about an upload that is called "slow" until the end of the test. */
  private final class SlowStore implements UploadStore {

    @Override
    public String sign(UUID name, String upload, int number, int length, byte[] checksum) {
      if (upload.equals("slow")) {
        waiting.countDown();
        try {
          if (!end.await(20, TimeUnit.SECONDS)) {
            throw new IllegalStateException("The test never ended");
          }
        } catch (InterruptedException e) {
          throw new IllegalStateException(e);
        }
      }
      return "https://uploads.example/";
    }

    @Override
    public String start(UUID name) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Optional<List<StoredPart>> parts(UUID name, String upload) {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean complete(UUID name, String upload, List<StoredPart> parts) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Optional<StoredFile> find(UUID name) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void cancel(UUID name, String upload) {
      throw new UnsupportedOperationException();
    }
  }

  private String sign(PracticeScope practice, String upload) {
    var shown =
        new Upload.Shown(
            UUID.randomUUID(),
            "invented.pdf",
            5,
            0,
            PartPlan.PART,
            IncomingState.UPLOADING,
            IncomingFiles.Purpose.RECORD,
            null,
            List.of());
    return files.sign(
        practice,
        new Upload(shown, UUID.randomUUID(), upload, 0, new TreeMap<>()),
        1,
        new byte[32]);
  }

  @Test
  void twoOfOnePracticeAreAskedAtOnceAndOthersGoOn() throws Exception {
    // Whether two practices share their places is chance for real ones. For these two it is known.
    assertThat(Math.floorMod(BUSY.hashCode(), 256))
        .isNotEqualTo(Math.floorMod(OTHER.hashCode(), 256));
    Callable<String> slow = () -> sign(BUSY, "slow");
    try (var callers = Executors.newFixedThreadPool(2)) {
      var first = callers.submit(slow);
      var second = callers.submit(slow);
      try {
        assertThat(waiting.await(20, TimeUnit.SECONDS)).isTrue();
        assertThatThrownBy(() -> sign(BUSY, "quick"))
            .isInstanceOf(TemporarilyUnavailableException.class);
        assertThat(sign(OTHER, "quick")).isNotNull();
      } finally {
        end.countDown();
      }
      for (var one : List.of(first, second)) {
        assertThat(one.get()).isNotNull();
      }
    }
    assertThat(sign(BUSY, "quick")).isNotNull();
  }
}
