package com.filesacross.transfers.directory;

import com.filesacross.core.details.AustralianState;
import java.util.UUID;

/**
 * An Old Practice, as every practice sees it. Nothing here may say who added it or confirmed its
 * address, or when.
 *
 * <p>One that a Patient only wrote on a public page looks the same, so that lists and pages need
 * nothing of their own for it. It is none, and only one practice ever sees it: see {@link #typed}.
 *
 * @param state null when it isn't in the Directory
 * @param phone as it is dialled within Australia
 * @param listing the public web page that shows the phone number
 * @param email the confirmed address, or null. Whether something may be sent there is a question
 *     for {@link Addresses}
 * @param sameAs the entry that stays, when the Super Admin found that both are the same Old
 *     Practice, or null. One of these two can't be chosen any more
 * @param isRejected whether the Super Admin found that nobody may use it
 */
public record DirectoryEntry(
    UUID id,
    String name,
    String suburb,
    AustralianState state,
    String phone,
    String listing,
    String email,
    UUID sameAs,
    boolean isRejected) {

  /**
   * What a Patient wrote because they didn't find it. Nothing can be sent there.
   *
   * @param id which counts only together with its SigningPack
   */
  public static DirectoryEntry typed(UUID id, String name, String suburb) {
    return new DirectoryEntry(id, name, suburb, null, null, null, null, null, false);
  }

  /** False for one that a Patient only wrote. */
  public boolean isInDirectory() {
    return state != null;
  }

  /** The one to use instead of this, or this one itself. It is never more than one step. */
  public UUID standing() {
    return sameAs == null ? id : sameAs;
  }
}
