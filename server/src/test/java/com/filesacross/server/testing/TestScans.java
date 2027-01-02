package com.filesacross.server.testing;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.ScanResults;
import jakarta.annotation.Priority;
import jakarta.enterprise.inject.Alternative;
import jakarta.inject.Singleton;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Takes the place of the virus scanner. It says only what a test puts here. */
@Alternative
@Priority(1)
@Singleton
public class TestScans implements ScanResults {

  private final List<Result> waiting = new ArrayList<>();
  private final List<Result> given = new ArrayList<>();
  private final List<UUID> asked = new ArrayList<>();
  private boolean isDown;

  public synchronized void clear() {
    waiting.clear();
    given.clear();
    asked.clear();
    isDown = false;
  }

  public synchronized void goDown() {
    isDown = true;
  }

  public synchronized void comeBack() {
    isDown = false;
  }

  /** The scanner says this. Its message comes until it is removed. */
  public synchronized void say(
      UUID file, String tag, String status, String result, String... reasons) {
    waiting.add(
        new Result(file, tag, status, result, List.of(reasons), "invented-" + UUID.randomUUID()));
  }

  /** What isn't removed yet. */
  public synchronized int left() {
    return waiting.size();
  }

  /** The messages that nobody removed come again. The real queue does this after 2 minutes. */
  public synchronized void comeAgain() {
    given.clear();
  }

  /** Those that a new scan was asked for, the first one first. */
  public synchronized List<UUID> asked() {
    return List.copyOf(asked);
  }

  @Override
  public synchronized List<Result> next() {
    answers();
    var next = waiting.stream().filter(one -> !given.contains(one)).limit(10).toList();
    given.addAll(next);
    return next;
  }

  @Override
  public synchronized void remove(Result result) {
    answers();
    waiting.remove(result);
  }

  @Override
  public synchronized void scanAgain(UUID storedName) {
    asked.add(storedName);
    answers();
  }

  private void answers() {
    if (isDown) {
      throw new TemporarilyUnavailableException("The virus scanner doesn't answer");
    }
  }
}
