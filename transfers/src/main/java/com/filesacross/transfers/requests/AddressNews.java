package com.filesacross.transfers.requests;

/**
 * What became of the address that a Request was sent to, as long as the Old Practice still has
 * something to do, or refused it. Never whose proposal it was, or which address is the new one.
 */
public enum AddressNews {
  /** Somebody wants to replace it. Until that is decided, the link is on hold. */
  PROPOSED,
  /** The Old Practice has another one now, so nothing that was sent works any more. */
  REPLACED,
  /**
   * Emails to it came back, and then somebody confirmed it again. So nothing that was sent before
   * works, although it is the same address.
   */
  CONFIRMED_AGAIN,
  /** Emails to it came back, or somebody there marked one as spam. Never whose email that was. */
  STOPPED;

  /** Whether the Old Practice has an address that is right now, and the Request must go there. */
  boolean isAddressRight() {
    return this == REPLACED || this == CONFIRMED_AGAIN;
  }
}
