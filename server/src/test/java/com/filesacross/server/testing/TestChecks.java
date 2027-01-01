package com.filesacross.server.testing;

import com.filesacross.core.files.Compared;
import com.filesacross.core.files.FileCheck;
import jakarta.annotation.Priority;
import jakarta.enterprise.inject.Alternative;
import jakarta.inject.Singleton;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Takes the place of our own look into files. It passes each one as that of the right person, until
 * a test says otherwise.
 */
@Alternative
@Priority(1)
@Singleton
public class TestChecks implements FileCheck {

  public static final Duration LONGEST = Duration.ofMinutes(16);

  private final List<Question> asked = new ArrayList<>();
  private Function<Question, Answer> answer = TestChecks::passed;
  private boolean isEnding = true;
  private int ended;

  public synchronized void clear() {
    asked.clear();
    isEnding = true;
    ended = 0;
    answer = TestChecks::passed;
  }

  /** As the program does when everything is right: without a question about it, it says nothing. */
  public static Answer passed(Question question) {
    return new Answer.Passed(question.wanted() == null ? null : Compared.MATCHED);
  }

  /** From now on. It can also do something first, or fail. */
  public synchronized void answer(Function<Question, Answer> next) {
    answer = next;
  }

  public void answer(Answer next) {
    answer(_ -> next);
  }

  public synchronized List<Question> asked() {
    return List.copyOf(asked);
  }

  /** Whether anybody can say that nothing is at work any more. */
  public synchronized void canEnd(boolean isPossible) {
    isEnding = isPossible;
  }

  /** How often somebody asked that. */
  public synchronized int ended() {
    return ended;
  }

  @Override
  public synchronized boolean endAll() {
    ended++;
    return isEnding;
  }

  @Override
  public Duration longest() {
    return LONGEST;
  }

  @Override
  public Answer look(Question question) {
    Function<Question, Answer> now;
    synchronized (this) {
      asked.add(question);
      now = answer;
    }
    return now.apply(question);
  }
}
