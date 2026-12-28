package com.filesacross.transfers.requests;

/** What became of unlocking an Upload Link. */
public enum UnlockResult {
  /** It can be used again, now or since before. */
  DONE,
  NOT_FOUND,
  /** It was locked again since the page was shown, or there is nothing to unlock any more. */
  CHANGED
}
