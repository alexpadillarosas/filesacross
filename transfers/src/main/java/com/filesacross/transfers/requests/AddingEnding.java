package com.filesacross.transfers.requests;

/** How a link for missing files ended, once what was added with it has arrived. */
public enum AddingEnding {
  /** One file was missing and something came, so the Record is complete as far as we can know. */
  COMPLETE,
  /** Several were missing. Nobody knows which of them came. */
  ADDED,
  /** Something was left out again. */
  INCOMPLETE
}
