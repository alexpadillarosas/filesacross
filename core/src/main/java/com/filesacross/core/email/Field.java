package com.filesacross.core.email;

import java.util.Set;

/** Everything that can be filled in an email. Nothing else can get into one. */
public enum Field {
  /** Of the reader. */
  PERSON_NAME(Audience.PEOPLE_OF_A_PRACTICE),
  PRACTICE_NAME(Audience.PEOPLE_OF_A_PRACTICE),
  /** How long the link works. */
  DAYS(Audience.PEOPLE_OF_A_PRACTICE),
  /** Never stored readable. It is filled in when the email is sent. */
  LINK(Audience.PEOPLE_OF_A_PRACTICE);

  private final Set<Audience> readers;

  Field(Audience... readers) {
    this.readers = Set.of(readers);
  }

  public boolean isFor(Audience audience) {
    return readers.contains(audience);
  }
}
