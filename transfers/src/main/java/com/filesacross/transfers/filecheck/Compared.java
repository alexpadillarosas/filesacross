package com.filesacross.transfers.filecheck;

/**
 * What came of comparing a file with the person that it must be about. The weakest first: of
 * several files together, the first one here counts. The words go to the server, which has its own
 * list of them.
 */
enum Compared {
  /** The date of birth is the same, and the name only in part. */
  DIFFERENT,
  /** There is text, and the name and the date of birth weren't found in it. */
  NOT_FOUND,
  /** There is no text, as in a picture. */
  NOT_READABLE,
  /**
   * The name and the date of birth are the same. A PDF says this as soon as both stand close to
   * each other on one page, whoever else is in it: a letter names other people, too. So it can't
   * tell a twin whose own record names this one, nor several people in one letter (D-108, D-134,
   * open).
   */
  MATCHED
}
