package com.filesacross.core.files;

/** Where a file stands that somebody sent (AD-7, AD-8). The names are stored. */
public enum IncomingState {
  UPLOADING,
  /** All of it has arrived. Nobody can open it, because nothing says yet that it is safe. */
  SCANNING,
  /** The scanner found no virus in exactly this file. Our own check looks into it next. */
  CHECKING,
  /** It is safe, and nothing says for certain whose it is, so whoever sends it is asked. */
  NEEDS_CONFIRMATION,
  /**
   * Everything that is checked today is right, or somebody said whose it is. It is released
   * together with all others that were sent with it, so until then it goes with those whose checks
   * don't end.
   */
  CLEARED,
  /**
   * The practice has it, in the store of its Records. Only this one can be downloaded. What ends
   * its time looks at the whole Request, and never at the file alone.
   */
  PASSED,
  /** Given up. It never comes back, and stays until the store has nothing left of it. */
  REMOVING;

  /**
   * Whether it is given up when what it was sent for ends, or when its own time is over. Never once
   * the practice has it.
   */
  boolean endsWithItsSubject() {
    return this != REMOVING && this != PASSED;
  }
}
