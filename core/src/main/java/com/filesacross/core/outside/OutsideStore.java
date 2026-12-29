package com.filesacross.core.outside;

/**
 * Where the log outside the database lies. Only {@link OutsideWork} uses it, and never inside a
 * transaction, because it can be slow. We can add to it, and can neither read, change nor remove
 * anything.
 */
public interface OutsideStore {

  /**
   * Adding the same entry again changes nothing, because the answer to the first time can have been
   * lost.
   *
   * @throws EntryRefusedException when the store will never take this entry
   * @throws com.filesacross.core.TemporarilyUnavailableException when it doesn't know that the
   *     entry is there
   */
  void add(OutsideEntry entry);
}
