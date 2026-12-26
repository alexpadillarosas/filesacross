package com.filesacross.transfers.requests;

/** As what somebody signs for a Patient. Nobody here decides whether it is valid. */
public enum Authority {
  PARENT,
  GUARDIAN,
  /** Under a power of attorney. */
  ATTORNEY,
  /** In the words of whoever signs. */
  OTHER
}
