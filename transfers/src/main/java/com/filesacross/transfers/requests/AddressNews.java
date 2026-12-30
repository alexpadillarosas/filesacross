package com.filesacross.transfers.requests;

/**
 * What became of the address that a Request was sent to, as long as the Old Practice still has
 * something to do. Never whose proposal it was, or which address is the new one.
 */
public enum AddressNews {
  /** Somebody wants to replace it. Until that is decided, the link is on hold. */
  PROPOSED,
  /** The Old Practice has another one now, so nothing that was sent works any more. */
  REPLACED
}
