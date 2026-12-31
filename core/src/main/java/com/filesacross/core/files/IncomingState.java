package com.filesacross.core.files;

/**
 * Where a file stands that somebody sent (AD-7). The names are stored. Later stories add those of
 * its checks, and the one with which it can be downloaded.
 */
public enum IncomingState {
  UPLOADING,
  /** All of it has arrived. Nobody can open it, because nothing says yet that it is safe. */
  SCANNING,
  /** Given up. It never comes back, and stays until the store has nothing left of it. */
  REMOVING;

  /**
   * Whether it is given up when what it was sent for ends. Never once the practice has it: the
   * story that releases files must say no here for those.
   */
  boolean endsWithItsSubject() {
    return this != REMOVING;
  }
}
