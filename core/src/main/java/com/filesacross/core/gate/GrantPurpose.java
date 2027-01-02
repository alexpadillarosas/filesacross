package com.filesacross.core.gate;

/**
 * What a visitor may do who opened something with a code or a link (AD-12): a closed list, to which
 * each story that lets visitors in adds its own.
 */
public enum GrantPurpose {
  /** Reading a form on a device of the practice, and signing it there. */
  SIGN_ON_TABLET(SigningDevice.TABLET),
  /** The same on the visitor's own phone. */
  SIGN_ON_PHONE(SigningDevice.PHONE),
  /**
   * Sending files to the practice, with a link in an email. It opens with a code that is sent to
   * the same address.
   */
  UPLOAD(null),
  /**
   * Reading a form and signing it, with a link in an email. The same question comes first as with a
   * code.
   */
  SIGN_BY_EMAIL(SigningDevice.EMAIL);

  private final SigningDevice device;

  GrantPurpose(SigningDevice device) {
    this.device = device;
  }

  /** Null for a purpose that isn't signing. */
  public SigningDevice device() {
    return device;
  }

  /**
   * Whether it goes on when what it opened is closed, so that the same link opens it again. Then
   * the question that comes first is asked again too.
   */
  public boolean outlivesSession() {
    return this == UPLOAD || this == SIGN_BY_EMAIL;
  }

  /**
   * @throws IllegalArgumentException for a public page, which needs no grant
   */
  public static GrantPurpose signingOn(SigningDevice device) {
    return switch (device) {
      case TABLET -> SIGN_ON_TABLET;
      case PHONE -> SIGN_ON_PHONE;
      case EMAIL -> SIGN_BY_EMAIL;
      case PUBLIC_PAGE -> throw new IllegalArgumentException("Nobody lets a visitor sign there");
    };
  }
}
