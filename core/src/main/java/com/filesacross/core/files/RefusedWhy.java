package com.filesacross.core.files;

/** Why a file isn't accepted (FR-17). The names are stored, and the page has words for each. */
public enum RefusedWhy {
  /** Only the scanner says so. */
  VIRUS,
  PASSWORD,
  /** Nobody can say what is in it. */
  NOT_SCANNABLE,
  /** It holds a kind of file that isn't accepted. */
  NOT_ACCEPTED,
  /** It isn't what its name says. */
  WRONG_KIND,
  DAMAGED,
  /** More comes out of it than is allowed. */
  TOO_MUCH
}
