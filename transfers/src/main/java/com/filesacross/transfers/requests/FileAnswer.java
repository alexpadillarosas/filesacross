package com.filesacross.transfers.requests;

/**
 * Whose a received file is, as somebody of the practice says it. The names are stored. Nobody
 * outside the practice ever learns which one it was.
 */
public enum FileAnswer {
  /** The Patient's, so it stays. */
  THEIRS,
  SOMEONE_ELSE,
  /** To be safe, it is blocked exactly like somebody else's. */
  CANT_TELL;

  boolean blocks() {
    return this != THEIRS;
  }
}
