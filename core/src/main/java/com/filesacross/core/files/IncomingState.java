package com.filesacross.core.files;

/**
 * Where a file stands that somebody sent (AD-7, AD-8). The names are stored. A later story adds the
 * one with which it can be downloaded.
 */
public enum IncomingState {
  UPLOADING,
  /** All of it has arrived. Nobody can open it, because nothing says yet that it is safe. */
  SCANNING,
  /** The scanner found no virus in exactly this file. Our own check looks into it next. */
  CHECKING,
  /** It is safe, and nothing says for certain whose it is, so whoever sends it is asked. */
  NEEDS_CONFIRMATION,
  /**
   * Everything that is checked today is right, or somebody said whose it is. Nothing takes it
   * further yet, so it goes with those whose checks don't end.
   */
  CLEARED,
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
