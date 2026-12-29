package com.filesacross.core.outside;

/** Exactly this entry is never taken, however often it is tried. The others still can be. */
public class EntryRefusedException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public EntryRefusedException(String what) {
    super(what);
  }
}
