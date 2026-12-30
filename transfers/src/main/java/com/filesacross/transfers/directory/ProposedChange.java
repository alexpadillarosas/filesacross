package com.filesacross.transfers.directory;

import java.time.Instant;
import java.util.UUID;

/**
 * A proposal to replace the email address of an Old Practice, for the practice that made it and for
 * the Super Admin. No other practice may ever see one: it learns only that there is one.
 *
 * @param phone the number that was called
 * @param listing the web page where the caller found it
 * @param oldEmail the address that it replaces
 * @param newEmail the address that the caller was given
 * @param proposedBy the name of the caller, also of one who left
 * @param isOfAsker whether whoever asks proposed it, in whatever role, and so can't approve it
 * @param isDoubtful whether the entry can be there twice, so that nobody can approve it now
 * @param decideBy when it ends if nobody decides
 * @param secondBy the name of the second person of the practice, or null when there was none
 * @param isDecidedBySuperAdmin whether the Super Admin decided, alone or after the second person
 * @param endedAt null while nobody has decided
 */
public record ProposedChange(
    UUID id,
    DirectoryEntry entry,
    String phone,
    String listing,
    String oldEmail,
    String newEmail,
    String proposedBy,
    Instant proposedAt,
    boolean isOfAsker,
    ChangeState state,
    boolean isDoubtful,
    Instant decideBy,
    String secondBy,
    boolean isDecidedBySuperAdmin,
    Instant endedAt) {

  public enum ChangeState {
    /** For a second person. */
    WAITING,
    /**
     * For the Super Admin. The practice doesn't hear why: it can be that another practice waits for
     * something from the old address (G-13).
     */
    WAITS_FOR_SUPER_ADMIN,
    /** The new address is the one of the entry, or was it. */
    APPROVED,
    REJECTED,
    /** By whoever proposed it. */
    TAKEN_BACK,
    /** Nobody decided. */
    TIMED_OUT,
    /** The practice was suspended. */
    CANCELLED,
    /** It was approved, but it was wrong. */
    REVERSED
  }
}
