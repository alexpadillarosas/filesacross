package com.filesacross.transfers.requests;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.signin.RunningTries;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.function.Supplier;

/**
 * How many questions that read all open Requests of a practice can run at the same moment, for all
 * practices and all such lists together. So most of the connections and of the memory are left to
 * everything else. One practice never has more than half of them, whatever its people open.
 */
@ApplicationScoped
public class ReadingPlaces {

  private static final int MOST = 8;

  private final RunningTries<String> all = new RunningTries<>(MOST);

  /** Of one practice, for everything together. */
  private final RunningTries<PracticeScope> ofPractice = new RunningTries<>(4);

  /** So two places are always left for the list and the Map. */
  private final RunningTries<String> others = new RunningTries<>(6);

  /** For the list and the Map. One too many is refused at once, before it takes a connection. */
  public <T> T run(PracticeScope scope, Supplier<T> work) {
    return ofPractice.run(scope, () -> all.run("all", work));
  }

  /** The same for the searches and for "Needs you". */
  public <T> T runOther(PracticeScope scope, Supplier<T> work) {
    return ofPractice.run(scope, () -> others.run("all", () -> all.run("all", work)));
  }
}
