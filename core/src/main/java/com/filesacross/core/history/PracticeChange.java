package com.filesacross.core.history;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One change in the details or the accounts of a practice, as its Practice Admin sees it.
 *
 * @param type a {@link HistoryEvent}
 * @param by never says who of FilesAcross it was
 * @param byName by the name of now or else the email, also of somebody who left. Null when it was
 *     nobody of the practice
 * @param about whom it was about, as above, or null
 * @param values what changed
 */
public record PracticeChange(
    UUID id,
    HistoryEvent type,
    Instant at,
    By by,
    String byName,
    String about,
    List<Value> values) {

  public enum By {
    PERSON,
    /** The Super Admin, who acted in the practice. */
    SUPPORT,
    /** The Super Admin or the server, from outside the practice. */
    FILESACROSS
  }

  /**
   * What a value is about: a detail of the practice, a role, the number that was called, or the
   * address of an invitation.
   */
  public enum What {
    NAME,
    PHONE,
    REPLY_INBOX,
    SOFTWARE,
    COLOUR,
    STATE,
    TIME_ZONE,
    PALETTE,
    ROLE,
    NUMBER_CALLED,
    EMAIL,
    PUBLIC_PAGE_ADDRESS
  }

  /**
   * @param before null when there was none
   * @param after null when there is none any more
   */
  public record Value(What what, String before, String after) {}

  /**
   * @param changes the newest first
   * @param isMoreLeft whether there are older ones, which the page doesn't show
   */
  public record Newest(List<PracticeChange> changes, boolean isMoreLeft) {}
}
