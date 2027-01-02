package com.filesacross.server.testing;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.RecordStore;
import com.filesacross.core.files.SavedAs;
import com.filesacross.core.files.UploadStore.StoredFile;
import jakarta.annotation.Priority;
import jakarta.enterprise.inject.Alternative;
import jakarta.inject.Singleton;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Takes the place of the store of the Records, beside {@link TestUploads}, and copies only what
 * lies there with the same tag and size. It can fail, or do something at a moment that a test
 * chooses.
 */
@Alternative
@Priority(1)
@Singleton
public class TestRecords implements RecordStore {

  public static final Duration LONGEST = Duration.ofSeconds(315);

  /** What ends the whole server. Nothing of ours catches it. */
  public static class Crash extends Error {
    private static final long serialVersionUID = 1L;
  }

  private final TestUploads uploads;
  private final Map<UUID, StoredFile> files = new ConcurrentHashMap<>();

  /** The store of blocked files. Nobody reads from it. */
  private final Set<UUID> blocked = ConcurrentHashMap.newKeySet();

  private final Map<Integer, Runnable> beforeCopy = new TreeMap<>();
  private final Map<Integer, Runnable> afterCopy = new TreeMap<>();
  private final Map<Integer, Runnable> beforeRemoval = new TreeMap<>();
  private final Map<Integer, Runnable> beforeLock = new TreeMap<>();
  private final Map<Integer, Runnable> afterLock = new TreeMap<>();
  private final Map<Integer, Runnable> afterLink = new TreeMap<>();
  private final List<UUID> linked = new ArrayList<>();
  private final List<UUID> copied = new ArrayList<>();
  private final List<UUID> locked = new ArrayList<>();
  private final List<UUID> removed = new ArrayList<>();
  private final Set<UUID> failing = ConcurrentHashMap.newKeySet();
  private volatile boolean isDown;

  private Runnable beforeFind;

  public TestRecords(TestUploads uploads) {
    this.uploads = uploads;
  }

  public synchronized void clear() {
    beforeFind = null;
    files.clear();
    blocked.clear();
    beforeCopy.clear();
    afterCopy.clear();
    beforeRemoval.clear();
    beforeLock.clear();
    afterLock.clear();
    afterLink.clear();
    linked.clear();
    copied.clear();
    locked.clear();
    removed.clear();
    failing.clear();
    isDown = false;
  }

  public void goDown() {
    isDown = true;
  }

  public void comeBack() {
    isDown = false;
    failing.clear();
  }

  /** Only for this one, and each time. */
  public void failFor(UUID name) {
    failing.add(name);
  }

  /**
   * Once.
   *
   * @param number of the copy since the last {@link #clear}, from 1
   */
  public synchronized void beforeCopy(int number, Runnable work) {
    beforeCopy.put(number, work);
  }

  /** Once the copy is there, and before anybody hears of it. */
  public synchronized void afterCopy(int number, Runnable work) {
    afterCopy.put(number, work);
  }

  public synchronized void beforeRemoval(int number, Runnable work) {
    beforeRemoval.put(number, work);
  }

  public synchronized void beforeLock(int number, Runnable work) {
    beforeLock.put(number, work);
  }

  /** Once the file is moved, and before anybody hears of it. */
  public synchronized void afterLock(int number, Runnable work) {
    afterLock.put(number, work);
  }

  /** Once the address is signed, and before anybody hears of it. */
  public synchronized void afterLink(int number, Runnable work) {
    afterLink.put(number, work);
  }

  /** In the order of the questions, each one as often as it was asked. */
  public synchronized List<UUID> linked() {
    return List.copyOf(linked);
  }

  public Set<UUID> names() {
    return Set.copyOf(files.keySet());
  }

  /** In the order of the questions, each one as often as it was asked. */
  public synchronized List<UUID> copied() {
    return List.copyOf(copied);
  }

  /** As above, each time that somebody asked to move a blocked file. */
  public synchronized List<UUID> locked() {
    return List.copyOf(locked);
  }

  /** What lies in the store of blocked files. */
  public Set<UUID> blocked() {
    return Set.copyOf(blocked);
  }

  public synchronized List<UUID> removed() {
    return List.copyOf(removed);
  }

  /** A copy that was still being written when everything here was deleted. */
  public void arriveLate(UUID name) {
    files.put(name, new StoredFile(3, "late"));
  }

  @Override
  public Copied copy(UUID name, String tag, long size) {
    int number;
    synchronized (this) {
      copied.add(name);
      number = copied.size();
    }
    run(beforeCopy, number);
    if (isDown || failing.contains(name)) {
      throw new TemporarilyUnavailableException("The store of the Records doesn't answer");
    }
    var there = uploads.lying(name);
    if (there.isEmpty()) {
      return Copied.GONE;
    }
    if (!there.get().tag().equals(tag)) {
      return Copied.CHANGED;
    }
    files.put(name, there.get());
    run(afterCopy, number);
    return there.get().size() == size ? Copied.YES : Copied.CHANGED;
  }

  /** For a file that no release here copied. */
  public void lay(UUID name, long size) {
    files.put(name, new StoredFile(size, "laid"));
  }

  /** As if a deletion that began long ago arrived only now. */
  public void lose(UUID name) {
    files.remove(name);
  }

  /** What lies there is only a part of the file. */
  public void cut(UUID name) {
    files.computeIfPresent(name, (_, file) -> new StoredFile(file.size() - 1, file.tag()));
  }

  /** Once, when somebody asks whether a file is there. */
  public synchronized void beforeFind(Runnable work) {
    beforeFind = work;
  }

  @Override
  public OptionalLong find(UUID name) {
    Runnable work;
    synchronized (this) {
      work = beforeFind;
      beforeFind = null;
    }
    if (work != null) {
      work.run();
    }
    if (isDown || failing.contains(name)) {
      throw new TemporarilyUnavailableException("The store of the Records doesn't answer");
    }
    var there = files.get(name);
    return there == null ? OptionalLong.empty() : OptionalLong.of(there.size());
  }

  /** Each address is another one. */
  @Override
  public Optional<Link> link(UUID name, long size, SavedAs savedAs) {
    int number;
    synchronized (this) {
      linked.add(name);
      number = linked.size();
    }
    var there = find(name);
    run(afterLink, number);
    return there.isPresent() && there.getAsLong() == size
        ? Optional.of(
            new Link("https://store.example/" + name + "?as=" + savedAs.name() + "&n=" + number))
        : Optional.empty();
  }

  /** As the program: again it is fine, also when nothing is there any more. */
  @Override
  public void lock(UUID name) {
    int number;
    synchronized (this) {
      locked.add(name);
      number = locked.size();
    }
    run(beforeLock, number);
    if (isDown || failing.contains(name)) {
      throw new TemporarilyUnavailableException("The store of blocked files doesn't answer");
    }
    if (files.remove(name) != null) {
      blocked.add(name);
    }
    uploads.lose(name);
    run(afterLock, number);
  }

  @Override
  public void remove(UUID name) {
    int number;
    synchronized (this) {
      removed.add(name);
      number = removed.size();
    }
    run(beforeRemoval, number);
    if (isDown || failing.contains(name)) {
      throw new TemporarilyUnavailableException("The store of the Records doesn't answer");
    }
    files.remove(name);
    blocked.remove(name);
  }

  @Override
  public Duration longest() {
    return LONGEST;
  }

  private void run(Map<Integer, Runnable> works, int number) {
    Runnable work;
    synchronized (this) {
      work = works.remove(number);
    }
    if (work != null) {
      work.run();
    }
  }
}
