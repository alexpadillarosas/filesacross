package com.filesacross.core.signin;

/** What came of a request about passkeys. */
public sealed interface PasskeyResult<T> {

  record Done<T>(T value) implements PasskeyResult<T> {}

  record Not<T>(Problem problem) implements PasskeyResult<T> {}

  enum Problem {
    /** Something that was shown or typed is wrong. The person never hears what. */
    REFUSED,
    /** Too many wrong tries, or too many open questions, from one address. */
    ADDRESS_BLOCKED,
    /** Used, out of date, replaced, or opened in another browser since. */
    LINK_REFUSED,
    NAME_MISSING,
    NAME_TOO_LONG,
    /** There are as many as there can be. One must go first. */
    TOO_MANY,
    /** A replacement must be added and used first. */
    TOO_FEW,
    /** It was removed, or used already. */
    NOT_FOUND,
    /** Asked again since, in another tab, or too long ago. Nothing was tried. */
    QUESTION_ENDED,
    /** The device can't say whose passkey it is, so nobody could sign in with it. */
    UNSUITABLE,
    /** The page shows an old list. It must show the new one, and what the next step ends. */
    LIST_CHANGED
  }
}
