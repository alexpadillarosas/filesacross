package com.filesacross.transfers.directory;

/**
 * What the Super Admin says about an entry that looks like an earlier one. Each entry gets one, and
 * nobody can take it back: afterwards, what was moved can't be told from what was always there.
 */
public enum EntryDecision {
  /** It is another Old Practice, so it is an entry like every other one from now on. */
  DIFFERENT,
  /** It is the same Old Practice as an earlier entry, and that one stays. */
  SAME,
  /** Nobody may use it. */
  REJECTED
}
