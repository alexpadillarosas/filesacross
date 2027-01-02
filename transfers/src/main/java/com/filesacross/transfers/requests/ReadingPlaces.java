package com.filesacross.transfers.requests;

import com.filesacross.core.signin.RunningTries;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.function.Supplier;

/**
 * How many questions that read all open Requests of a practice can run at the same moment, for all
 * practices and all such lists together. So most of the connections and of the memory are left to
 * everything else.
 */
@ApplicationScoped
public class ReadingPlaces {

  private static final int MOST = 8;

  private final RunningTries<String> all = new RunningTries<>(MOST);

  /** One too many is refused at once, before it takes a connection. */
  <T> T run(Supplier<T> work) {
    return all.run("all", work);
  }
}
