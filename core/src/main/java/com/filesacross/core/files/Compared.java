package com.filesacross.core.files;

/**
 * What came of comparing a file with the person that it was sent for (AD-17). The names are stored.
 * What was found in it is known to nobody.
 */
public enum Compared {
  /** The name and the date of birth are the same. Only this one needs no question. */
  MATCHED,
  /** The date of birth is the same, and the name only in part. */
  DIFFERENT,
  /** Nothing says whose it is. */
  NOT_FOUND,
  /** It is a picture, or a scan. */
  NOT_READABLE
}
