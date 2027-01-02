package com.filesacross.core.email;

import java.util.Set;

/** Everything that can be filled in an email. Nothing else can get into one. */
public enum Field {
  /** What somebody is in the practice, or will be, in words of ours. */
  ROLE(Audience.PEOPLE_OF_A_PRACTICE),
  /** The last checked one, or the one that the Super Admin gave it (AD-9). */
  PRACTICE_NAME(
      Audience.PEOPLE_OF_A_PRACTICE,
      Audience.SUPER_ADMIN,
      Audience.OUTSIDER,
      Audience.SIGNER,
      Audience.PAGE_VISITOR,
      Audience.PRIVATE_PERSON),
  /** Of the practice, the last checked one, and never a newer one. */
  PHONE(Audience.OUTSIDER, Audience.SIGNER, Audience.PAGE_VISITOR, Audience.PRIVATE_PERSON),
  /** Of the other business itself, as it stands in the shared list. */
  BUSINESS_NAME(Audience.OUTSIDER),
  /** Whether it is urgent, in words of ours, or empty. */
  URGENT(Audience.OUTSIDER),
  /** That the practice takes no USB sticks, in words of ours, or empty when it does. */
  USB(Audience.OUTSIDER),
  /** How it stands with the request that the email is about, in words of ours. Never empty. */
  SO_FAR(Audience.OUTSIDER),
  /** Who reset a sign-in, in words of ours. */
  RESET_BY(Audience.PEOPLE_OF_A_PRACTICE),
  /** Who can reset the sign-in of the reader, in words of ours. */
  HELP(Audience.ACCOUNT_HOLDER),
  /** How long the link works, or how long something has lasted. */
  DAYS(Audience.PEOPLE_OF_A_PRACTICE, Audience.SUPER_ADMIN),
  /** How long the link works, when that is a day or so. */
  HOURS(Audience.PEOPLE_OF_A_PRACTICE),
  /** How long the code works. */
  MINUTES(Audience.PEOPLE_OF_A_PRACTICE, Audience.OUTSIDER, Audience.PAGE_VISITOR),
  /** The ID of a stored file. */
  FILE(Audience.SUPER_ADMIN),
  /** How many files wait too long and for what, in sentences of ours. */
  LATE_FILES(Audience.SUPER_ADMIN),
  /** When something happened, to the minute, with the name of the time zone. */
  SENT_AT(Audience.OUTSIDER),
  /** How many files somebody sent. Only the number. */
  NUMBER_OF_FILES(Audience.REPLY_INBOX, Audience.OUTSIDER),
  /** When the practice confirmed something, in the same way. */
  CONFIRMED_AT(Audience.REPLY_INBOX, Audience.OUTSIDER),
  /** That others were blocked because of a virus and are deleted too, when there are any. */
  BLOCKED_FILES(Audience.REPLY_INBOX, Audience.OUTSIDER),
  /**
   * Until when somebody can still add a file that was left out and how, or that there is nothing to
   * do. In sentences of ours, and never empty.
   */
  UNTIL(Audience.OUTSIDER),
  /** That files which arrived before aren't affected, in sentences of ours, when there are any. */
  ARRIVED_BEFORE(Audience.OUTSIDER),
  /**
   * That files which were still being checked aren't used and are deleted, in words of ours, or
   * empty when there were none.
   */
  UNUSED_FILES(Audience.OUTSIDER),
  /** Of a request. It says nothing about whom the request is for. */
  REFERENCE(Audience.REPLY_INBOX, Audience.OUTSIDER),
  /** A day, in words of ours. */
  DATE(Audience.REPLY_INBOX, Audience.SIGNER),
  /** Never stored readable. It is filled in when the email is sent. */
  LINK(Audience.PEOPLE_OF_A_PRACTICE),
  /** As above, but it is nowhere at all while the email waits: it is made again from its grant. */
  UPLOAD_LINK(Audience.OUTSIDER),
  /** Like a link: whoever has it can use it. */
  CODE(Audience.PEOPLE_OF_A_PRACTICE, Audience.OUTSIDER, Audience.PAGE_VISITOR),
  /** Never stored readable, as {@link #LINK}. */
  FORM_LINK(Audience.SIGNER),
  /** That it is about a request, or about one of several, in words of ours. Never which one. */
  WHICH(Audience.PRIVATE_PERSON);

  private final Set<Audience> readers;

  Field(Audience... readers) {
    this.readers = Set.of(readers);
  }

  /** Whether it gives access to something. It never waits readable in the outbox. */
  boolean isSecret() {
    return isLink() || this == CODE;
  }

  /** Whether it is an address to open, which stands on a line of its own. */
  boolean isLink() {
    return this == LINK || this == UPLOAD_LINK || this == FORM_LINK;
  }

  /** Whether it must stand in the text exactly once, because the email is no use without it. */
  boolean isNeededOnce() {
    return isSecret()
        || this == SO_FAR
        || this == BLOCKED_FILES
        || this == UNTIL
        || this == ARRIVED_BEFORE
        || this == WHICH
        || this == UNUSED_FILES;
  }

  /**
   * Whether the program writes all of it, with nothing in it that anybody typed. Only then can it
   * name our own address as it is. Whoever adds a field here must show that nothing typed can get
   * into it, also not the name of a practice.
   */
  boolean isOnlyOurs() {
    return this == UNTIL;
  }

  /** Whether there is an email in which it says nothing. */
  boolean canBeEmpty() {
    return this == URGENT
        || this == USB
        || this == BLOCKED_FILES
        || this == ARRIVED_BEFORE
        || this == UNUSED_FILES;
  }

  public boolean isFor(Audience audience) {
    return readers.contains(audience);
  }
}
