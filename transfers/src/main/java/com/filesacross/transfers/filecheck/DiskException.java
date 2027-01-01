package com.filesacross.transfers.filecheck;

/**
 * The disk or this program failed, and not the file. So nothing is said about the file, and it is
 * tried again.
 */
final class DiskException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** Without the cause, whose text can hold the name of a file. */
  DiskException() {
    super("The disk failed", null, false, false);
  }
}
