package com.filesacross.transfers.directory;

import java.time.Instant;
import java.util.UUID;

/**
 * A call to an Old Practice, for the practice that made it and for the Super Admin. No other
 * practice may ever see one.
 *
 * @param phone the number that was called
 * @param listing the web page where the caller found it
 * @param email the address that the caller was given
 * @param calledBy the name of the caller, also of one who left
 * @param isOfAsker whether whoever asks is the caller, who can't be the second person
 * @param isDoubtful whether the entry can be there twice, so that nobody can confirm it now
 * @param endedAt null while it waits, and when another practice was faster and nobody decided since
 * @param decidedBy the name of the second person, or null when there was none or it was the Super
 *     Admin
 */
public record RecordedCall(
    UUID id,
    DirectoryEntry entry,
    String phone,
    String listing,
    String email,
    String calledBy,
    Instant calledAt,
    boolean isOfAsker,
    CallState state,
    boolean isDoubtful,
    Instant endedAt,
    String decidedBy,
    boolean isDecidedBySuperAdmin) {

  public enum CallState {
    /** For a second person, who opens the web page. */
    WAITING,
    /** The address is the one of the entry. */
    CONFIRMED,
    /** The second person didn't find the number on the web page. */
    NOT_LISTED,
    /** Because of another call. */
    OVERTAKEN
  }
}
