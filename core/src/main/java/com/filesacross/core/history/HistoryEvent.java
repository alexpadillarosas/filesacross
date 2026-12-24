package com.filesacross.core.history;

/** What the History can record. A name never changes its meaning, because entries stay forever. */
public enum HistoryEvent {
  ACCOUNT_CREATED,
  /** Before the set-up was finished. The addresses themselves are not in the History. */
  EMAIL_CHANGED,
  SET_UP_LINK_MADE,
  SET_UP_FINISHED,
  SIGN_IN_RESET,
  SIGNED_IN,
  SIGN_IN_REFUSED,
  /** Too many wrong tries for one account. Later tries are refused until the lock ends. */
  SIGN_IN_LOCKED,
  /** Too many wrong tries from one address, whatever the accounts were. */
  ADDRESS_BLOCKED,
  SIGNED_OUT
}
