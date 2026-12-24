package com.filesacross.core.gate;

import java.util.UUID;

/** Who wants to do something. */
public sealed interface Caller {

  /** Anyone who isn't signed in. */
  record Visitor() implements Caller {}

  /**
   * A signed-in person.
   *
   * @param practice as it is at this moment, or null for the Super Admin
   */
  record Person(UUID id, Role role, PracticeState practice) implements Caller {}

  /** Somebody whose sign-in misses a step. Until then, that step is all they may do. */
  record Unfinished(UUID id, Role role, Step step) implements Caller {}

  /** What can be missing. */
  enum Step {
    /** After a recovery code: the old authenticator app has stopped, and a new one is needed. */
    NEW_APP,
    /** The recovery codes must be saved. */
    SAVE_CODES
  }

  /** The private command, which only an administrator of the server can run. */
  record ServerCommand() implements Caller {}

  /**
   * The server itself, with a job or an email of one practice.
   *
   * @param practice as it is at this moment
   */
  record Worker(PracticeState practice) implements Caller {}
}
