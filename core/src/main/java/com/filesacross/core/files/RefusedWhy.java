package com.filesacross.core.files;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/** Why a file isn't accepted (FR-17). The names are stored, and the page has words for each. */
public enum RefusedWhy {
  /** Only the scanner says so. */
  VIRUS,
  PASSWORD,
  /** Nobody can say what is in it. */
  NOT_SCANNABLE,
  /** It holds a kind of file that isn't accepted. */
  NOT_ACCEPTED,
  /** It isn't what its name says. */
  WRONG_KIND,
  DAMAGED,
  /** More comes out of it than is allowed. */
  TOO_MUCH,
  /** It is certainly about somebody else than the one that it was sent for. */
  OTHER_PERSON,
  /** It is about more than one person. */
  SEVERAL_PEOPLE,
  /** Whoever sent it looked into it and said so, after nobody else could. */
  NOT_THEIRS;

  /** Those of {@link #isAboutAnother}. */
  public static final Set<RefusedWhy> ABOUT_ANOTHER =
      Collections.unmodifiableSet(EnumSet.of(OTHER_PERSON, SEVERAL_PEOPLE));

  /**
   * Whether something is missing when the sender goes on without it. Not when somebody said that it
   * was never meant to be sent: nobody asks for it then.
   */
  public boolean makesIncomplete() {
    return this != NOT_THEIRS;
  }

  /** Whether our own check can say so. The scanner says one, and another one only a person. */
  public boolean isOfOurCheck() {
    return this != VIRUS && this != NOT_THEIRS;
  }

  /** Whether the practice must hear of it at once: perhaps what it asked for is wrong. */
  public boolean isAboutAnother() {
    return ABOUT_ANOTHER.contains(this);
  }
}
