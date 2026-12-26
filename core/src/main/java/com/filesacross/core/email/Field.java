package com.filesacross.core.email;

import java.util.Set;

/** Everything that can be filled in an email. Nothing else can get into one. */
public enum Field {
  /** What somebody is in the practice, or will be, in words of ours. */
  ROLE(Audience.PEOPLE_OF_A_PRACTICE),
  /** The last checked one, or the one that the Super Admin gave it (AD-9). */
  PRACTICE_NAME(Audience.PEOPLE_OF_A_PRACTICE, Audience.SUPER_ADMIN),
  /** Who reset a sign-in, in words of ours. */
  RESET_BY(Audience.PEOPLE_OF_A_PRACTICE),
  /** Who can reset the sign-in of the reader, in words of ours. */
  HELP(Audience.ACCOUNT_HOLDER),
  /** How long the link works. */
  DAYS(Audience.PEOPLE_OF_A_PRACTICE),
  /** How long the link works, when that is a day or so. */
  HOURS(Audience.PEOPLE_OF_A_PRACTICE),
  /** How long the code works. */
  MINUTES(Audience.PEOPLE_OF_A_PRACTICE),
  /** The ID of a stored file. */
  FILE(Audience.SUPER_ADMIN),
  /** Of a request. It says nothing about whom the request is for. */
  REFERENCE(Audience.REPLY_INBOX),
  /** A day, in words of ours. */
  DATE(Audience.REPLY_INBOX),
  /** Never stored readable. It is filled in when the email is sent. */
  LINK(Audience.PEOPLE_OF_A_PRACTICE),
  /** Like a link: whoever has it can use it. */
  CODE(Audience.PEOPLE_OF_A_PRACTICE);

  private final Set<Audience> readers;

  Field(Audience... readers) {
    this.readers = Set.of(readers);
  }

  /** Whether it gives access to something. It never waits readable in the outbox. */
  boolean isSecret() {
    return this == LINK || this == CODE;
  }

  public boolean isFor(Audience audience) {
    return readers.contains(audience);
  }
}
