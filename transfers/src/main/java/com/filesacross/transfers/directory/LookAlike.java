package com.filesacross.transfers.directory;

/**
 * Another entry, as the Super Admin compares it with one that waits.
 *
 * @param isSamePhone whether both have the same phone number
 * @param isSimilarName whether both have a name like the other's in a suburb like the other's
 * @param isWaiting whether it waits too. Then that one must be decided first
 * @param entry with its confirmed address, if it has one. When it is rejected, nobody can use it
 * @param behind who stands behind it, only when it is one that could stay. Otherwise null. No
 *     practice may ever learn this
 */
public record LookAlike(
    DirectoryEntry entry,
    boolean isSamePhone,
    boolean isSimilarName,
    boolean isWaiting,
    Behind behind) {

  /**
   * Which practices made an entry what it is.
   *
   * @param addedBy the name of the practice, or null when nothing says it
   * @param confirmedBy the name of the practice that confirmed the address of now, or null without
   *     one
   * @param isOnePractice whether that is one and the same
   * @param isSeenByPlatform whether the Super Admin was the second person for that address
   */
  public record Behind(
      String addedBy, String confirmedBy, boolean isOnePractice, boolean isSeenByPlatform) {}

  /** Whether it could be the one that stays. */
  boolean isNormal() {
    return !isWaiting && !entry.isRejected() && entry.sameAs() == null;
  }

  LookAlike with(Behind who) {
    return new LookAlike(entry, isSamePhone, isSimilarName, isWaiting, who);
  }
}
