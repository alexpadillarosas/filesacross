package com.filesacross.core.files;

import java.time.Instant;
import java.util.UUID;

/** What became of adding a file. */
public sealed interface AddedFile {

  /** It can be sent now. The same press gives the same file. */
  record Begun(UUID file) implements AddedFile {}

  /** Nothing was begun. */
  record Refused(Why why) implements AddedFile {}

  /** There were too many within a day. Nothing was begun. */
  record Limit(Instant nextAt) implements AddedFile {}

  /** This press began one before, which was removed since. */
  record Gone() implements AddedFile {}

  enum Why {
    /** Its name says that it is of a kind that isn't accepted, or of none. */
    KIND,
    EMPTY,
    /** With the others that are there. */
    TOO_LARGE,
    TOO_MANY,
    /** It has none, or one that is too long. */
    NAME
  }
}
