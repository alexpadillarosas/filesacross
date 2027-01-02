package com.filesacross.transfers.requests;

/**
 * How a Record arrived without us. The History says it too, and the Super Admin sees how often each
 * was chosen in a practice (SM-1). No email and no page of a visitor says it.
 */
public enum Route {
  USB,
  PAPER,
  SECURE_MESSAGING,
  /** Without words of its own, because those could name somebody. A note has room for them. */
  OTHER
}
