package com.filesacross.core.gate;

/**
 * What a visitor may do who opened something with a code or a link (AD-12): a closed list, to which
 * each story that lets visitors in adds its own.
 */
public enum GrantPurpose {
  /** Reading a form on a device of the practice, and signing it there. */
  SIGN_ON_TABLET(SigningDevice.TABLET),
  /** The same on the visitor's own phone. */
  SIGN_ON_PHONE(SigningDevice.PHONE);

  private final SigningDevice device;

  GrantPurpose(SigningDevice device) {
    this.device = device;
  }

  public SigningDevice device() {
    return device;
  }

  public static GrantPurpose signingOn(SigningDevice device) {
    return switch (device) {
      case TABLET -> SIGN_ON_TABLET;
      case PHONE -> SIGN_ON_PHONE;
    };
  }
}
