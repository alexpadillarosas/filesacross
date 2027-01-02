package com.filesacross.core.gate;

import java.util.UUID;

/** Who wants to do something. */
public sealed interface Caller {

  /** Anyone who isn't signed in, and has opened nothing. */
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

  /**
   * Somebody who isn't signed in and opened one thing of one practice with a secret code. Nothing
   * else of the practice is theirs: which thing it is, the grant says.
   *
   * @param grant that the code belongs to
   * @param practice as it is at this moment
   * @param isConfirmed whether they gave the right answer to the question that comes first, or the
   *     code that was emailed. Before that, they may see nothing private
   */
  record GrantHolder(UUID grant, GrantPurpose purpose, PracticeState practice, boolean isConfirmed)
      implements Caller {}

  /**
   * Somebody who isn't signed in and has the public page of one practice open. It is no grant, and
   * says nothing about the person.
   *
   * @param page or null for an address that nobody has
   * @param practice as it is at this moment, or null as above
   * @param isConfirmed whether they gave the right code for the email address on the one form that
   *     is asked about. It is false for everything else on the page
   */
  record PageVisitor(UUID page, PracticeState practice, boolean isConfirmed) implements Caller {

    /** As long as nothing was confirmed. */
    public PageVisitor(UUID page, PracticeState practice) {
      this(page, practice, false);
    }
  }

  /**
   * The Super Admin, who acts in one practice to help with its settings and accounts. This is no
   * {@link Person}, so whatever doesn't name it refuses it.
   *
   * @param entry the stored one that says so, for one tab
   * @param practice as it is at this moment
   */
  record Helper(UUID id, UUID entry, PracticeState practice) implements Caller {}

  /**
   * Somebody whose request names an entry that doesn't count, because it ended or was never theirs.
   * They can't do what they could without it: that would be with other rights than the page shows.
   *
   * @param person who it is without the entry
   */
  record FormerHelper(Caller person) implements Caller {}

  /** The private command, which only an administrator of the server can run. */
  record ServerCommand() implements Caller {}

  /**
   * The server itself, with a job or an email of one practice.
   *
   * @param practice as it is at this moment
   */
  record Worker(PracticeState practice) implements Caller {}
}
