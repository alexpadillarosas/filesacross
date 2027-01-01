package com.filesacross.core.gate;

/**
 * Where a form is signed. Staff choose it when they show a code or email a link. The names are
 * stored.
 */
public enum SigningDevice {
  /** Of the practice. */
  TABLET,
  /** The own one of whoever signs. */
  PHONE,
  /** One of whoever signs, with a link that was emailed. Nobody saw which one it is. */
  EMAIL
}
