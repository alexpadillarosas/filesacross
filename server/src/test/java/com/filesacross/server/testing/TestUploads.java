package com.filesacross.server.testing;

import static com.filesacross.server.testing.KnownSecrets.remember;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.UploadStore;
import com.filesacross.core.files.UploadSwitch;
import jakarta.annotation.Priority;
import jakarta.enterprise.inject.Alternative;
import jakarta.inject.Singleton;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Takes the place of the store of incoming files, and is as strict: the cases in UploadStoreCases
 * run against this and against the real program. It also is the browser that sends the parts, and
 * it can fail, or do something at a moment that a test chooses.
 */
@Alternative
@Priority(1)
@Singleton
public class TestUploads implements UploadStore, UploadSwitch {

  /** As infra/server/bin/upload-one says it. */
  private static final Duration LIFE = Duration.ofMinutes(5);

  /** Of the store. Only the last part can be smaller. */
  private static final int SMALLEST_PART = 5 * 1024 * 1024;

  /** What the store is asked. */
  public enum Question {
    START,
    SIGN,
    PARTS,
    COMPLETE,
    FIND,
    CANCEL
  }

  private record Begun(UUID name, TreeMap<Integer, StoredPart> parts) {}

  private record Signed(String upload, int number, int length, byte[] checksum, Instant until) {}

  private final Clock clock;
  private final Map<String, Begun> uploads = new ConcurrentHashMap<>();
  private final Map<UUID, StoredFile> files = new ConcurrentHashMap<>();
  private final Map<String, Signed> addresses = new ConcurrentHashMap<>();
  private final Map<Question, Runnable> before = new ConcurrentHashMap<>();
  private final Map<Question, Runnable> after = new ConcurrentHashMap<>();
  private final List<Question> asked = new ArrayList<>();
  private final Set<String> notNamed = ConcurrentHashMap.newKeySet();
  private volatile boolean isOn;
  private volatile boolean isDown;

  public TestUploads(Clock clock) {
    this.clock = clock;
    clear();
  }

  /** Empty, reachable and switched on. */
  public final synchronized void clear() {
    uploads.clear();
    files.clear();
    addresses.clear();
    before.clear();
    after.clear();
    asked.clear();
    notNamed.clear();
    isOn = true;
    isDown = false;
  }

  @Override
  public boolean isOn() {
    return isOn;
  }

  public void switchOff() {
    isOn = false;
  }

  public void goDown() {
    isDown = true;
  }

  public void comeBack() {
    isDown = false;
  }

  /** Once, just before the store answers this. */
  public void before(Question question, Runnable work) {
    before.put(question, work);
  }

  /** Once, when it is done, and before anybody hears of it. */
  public void after(Question question, Runnable work) {
    after.put(question, work);
  }

  /** How often it was asked this. */
  public synchronized long times(Question question) {
    return asked.stream().filter(question::equals).count();
  }

  /** The files and unfinished uploads that are there. */
  public int count() {
    return uploads.size() + files.size();
  }

  public int countFiles() {
    return files.size();
  }

  /** From now on, no list of uploads names those that are there. They still take parts. */
  public void stopNaming() {
    notNamed.addAll(uploads.keySet());
  }

  /** As if it had forgotten all unfinished uploads. */
  public void loseUploads() {
    uploads.clear();
  }

  /** As if it had kept something else than what was signed. */
  public void changeParts(long size, byte[] checksum) {
    for (var upload : uploads.values()) {
      upload
          .parts()
          .replaceAll((number, part) -> new StoredPart(number, size, part.tag(), checksum));
    }
  }

  /**
   * Something of this name is there again, because it was on its way before the store was asked.
   */
  public void arriveLate(UUID name, boolean isWhole) {
    if (isWhole) {
      files.put(name, new StoredFile(3, "late"));
    } else {
      uploads.put(UUID.randomUUID().toString(), new Begun(name, new TreeMap<>()));
    }
  }

  /** What lies there, without a question to the store. */
  Optional<StoredFile> lying(UUID name) {
    return Optional.ofNullable(files.get(name));
  }

  /** As if somebody had written another file over it, which nobody has scanned. */
  public void exchange(UUID name, long size, String tag) {
    files.put(name, new StoredFile(size, tag));
  }

  public void lose(UUID name) {
    files.remove(name);
  }

  @Override
  public String start(UUID name) {
    return answer(
        Question.START,
        () -> {
          var upload = remember("invented-upload-" + UUID.randomUUID());
          uploads.put(upload, new Begun(name, new TreeMap<>()));
          return upload;
        });
  }

  @Override
  public String sign(UUID name, String upload, int number, int length, byte[] checksum) {
    return answer(
        Question.SIGN,
        () -> {
          var address =
              "https://uploads.example/%s?partNumber=%d&uploadId=%s&X-Amz-Signature=%s"
                  .formatted(name, number, upload, remember("invented-" + UUID.randomUUID()));
          addresses.put(
              address, new Signed(upload, number, length, checksum, clock.instant().plus(LIFE)));
          return address;
        });
  }

  /**
   * What a browser does with an address.
   *
   * @return whether the store took it
   */
  public boolean put(String address, byte[] content) {
    var signed = addresses.get(address);
    if (signed == null
        || !clock.instant().isBefore(signed.until())
        || content.length != signed.length()
        || !Arrays.equals(sha256(content), signed.checksum())) {
      return false;
    }
    var upload = uploads.get(signed.upload());
    if (upload == null) {
      return false;
    }
    synchronized (upload) {
      upload
          .parts()
          .put(
              signed.number(),
              new StoredPart(
                  signed.number(),
                  content.length,
                  HexFormat.of().formatHex(sha256(content), 0, 16),
                  signed.checksum()));
    }
    return true;
  }

  @Override
  public Optional<List<StoredPart>> parts(UUID name, String upload) {
    return answer(
        Question.PARTS, () -> of(name, upload).map(begun -> List.copyOf(begun.parts().values())));
  }

  private Optional<Begun> of(UUID name, String upload) {
    return Optional.ofNullable(uploads.get(upload)).filter(begun -> begun.name().equals(name));
  }

  @Override
  public boolean complete(UUID name, String upload, List<StoredPart> parts) {
    return answer(
        Question.COMPLETE,
        () -> {
          var begun = of(name, upload);
          if (begun.isEmpty()) {
            return false;
          }
          for (var at = 0; at < parts.size(); at++) {
            var part = parts.get(at);
            var there = begun.get().parts().get(part.number());
            if (there == null
                || !there.tag().equals(part.tag())
                || !Arrays.equals(there.checksum(), part.checksum())
                || at > 0 && parts.get(at - 1).number() >= part.number()
                || at < parts.size() - 1 && there.size() < SMALLEST_PART) {
              throw new TemporarilyUnavailableException("The upload store could not complete");
            }
          }
          if (parts.isEmpty()) {
            throw new TemporarilyUnavailableException("The upload store could not complete");
          }
          uploads.remove(upload);
          files.put(
              name,
              new StoredFile(
                  parts.stream().mapToLong(StoredPart::size).sum(), "invented-" + parts.size()));
          return true;
        });
  }

  @Override
  public Optional<StoredFile> find(UUID name) {
    return answer(Question.FIND, () -> Optional.ofNullable(files.get(name)));
  }

  @Override
  public void cancel(UUID name, String upload) {
    answer(
        Question.CANCEL,
        () -> {
          uploads
              .entrySet()
              .removeIf(begun ->
                  begun.getValue().name().equals(name)
                      && (begun.getKey().equals(upload) || !notNamed.contains(begun.getKey())));
          files.remove(name);
          return true;
        });
  }

  private <T> T answer(Question question, java.util.function.Supplier<T> work) {
    synchronized (this) {
      asked.add(question);
    }
    run(before.remove(question));
    if (isDown) {
      throw new TemporarilyUnavailableException("The upload store doesn't answer");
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

  public static byte[] sha256(byte[] content) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(content);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
