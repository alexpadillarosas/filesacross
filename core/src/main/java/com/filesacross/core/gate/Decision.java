package com.filesacross.core.gate;

/** The answer of the {@link Gate}: allowed, or the reason why not. */
public enum Decision {
  ALLOWED,
  NOT_SIGNED_IN,
  NOT_ALLOWED,
  PRACTICE_SUSPENDED,
  PRODUCT_OFF
}
