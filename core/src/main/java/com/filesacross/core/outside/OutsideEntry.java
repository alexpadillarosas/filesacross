package com.filesacross.core.outside;

import java.time.Instant;
import java.util.UUID;

/**
 * One change that a restored backup must not undo, as it stands in the log outside the database. It
 * holds IDs, and nothing about anybody: no name, address, Reference, reason or note.
 *
 * @param line of numbers. A restored database starts another one
 * @param number goes up by one with each entry of a line, so that a missing one is noticed
 * @param id its own
 * @param subject what it is about, which its kind says
 * @param mark which state of the subject it is about, or null when that doesn't matter
 */
public record OutsideEntry(
    UUID line,
    long number,
    UUID id,
    Kind kind,
    UUID practice,
    UUID subject,
    UUID mark,
    Instant at) {

  /** The database has the same list. A later kind is added there and here. */
  public enum Kind {
    /** A Request. Nobody can open it again. */
    REQUEST_WITHDRAWN,
    /** A Request. The practice can open it again later. */
    REQUEST_CLOSED,
    /** What one signature was for. A check of the private person doesn't count any more. */
    PERSON_NOT_BELIEVED,
    /**
     * A business in the shared list. Its email address isn't used any more. The mark is the one of
     * the confirmation of that address, so a later address of the same business isn't meant. There
     * is another entry when an email to it is marked as spam later. None says which of the two it
     * was, so whoever restores a backup takes each for spam.
     */
    ADDRESS_STOPPED,
    /** A note on a Request, by its own ID. Its text must not come back. */
    NOTE_DELETED,
    /**
     * As above, but the business has another address since. The mark is the one of the address that
     * was replaced. A backup from before knows only that one. The log can't say the new one, so
     * whoever restores the backup stops the old one until somebody phones the business.
     */
    ADDRESS_REPLACED,
    /**
     * The same after a replacement that was wrong. The mark is the one of the wrong address. Here
     * too, the address in a backup is stopped until somebody phones.
     */
    ADDRESS_REVERSED,
    /**
     * As above, but emails to the address came back, and then somebody phoned and it was right all
     * the same. The mark is the one that was stopped. What was sent before must stay dead, and only
     * another call gives the address another mark. So here too, the address in a backup is stopped
     * until somebody phones.
     */
    ADDRESS_CONFIRMED_AGAIN,
    /**
     * A Request that closed by itself, because the time of its link was over. As with one that was
     * closed, the practice can open it again later, but its Old Practice reads another reason.
     */
    REQUEST_EXPIRED,
    /**
     * A Request. The practice opened it again, to the step before it was sent. So whatever had been
     * sent for it stays dead. It can end again later, so its entries count in their order.
     */
    REQUEST_REOPENED,
    /**
     * Files that were received together. Somebody confirmed that they belong to the right person,
     * so every copy was deleted, and none may come back.
     */
    FILES_CONFIRMED,
    /** The same, but because nobody confirmed them in time. */
    FILES_NOT_COLLECTED,
    /**
     * A Request. What it asked for arrived another way, so it is complete and its link stays dead.
     * How it arrived isn't said. The practice can ask for more files later, so its entries count in
     * their order.
     */
    REQUEST_ARRIVED
  }

  /** Of the text below. Whoever reads the log refuses one that it doesn't know. */
  private static final int VERSION = 1;

  /** As it is written, on one line. */
  public String text() {
    return "%d %s %d %s %s %s %s %s %s"
        .formatted(
            VERSION, line, number, id, kind, practice, subject, mark == null ? "-" : mark, at);
  }

  /**
   * Its place in the store: the folder of its line, and a file with its number and its own ID. So
   * what is there under this name is the same entry. infra/server/bin/log-one makes the same name.
   */
  public String name() {
    return "%s/%012d-%s".formatted(line, number, id);
  }
}
