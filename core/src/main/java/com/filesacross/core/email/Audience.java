package com.filesacross.core.email;

/** Who reads an email. Each {@link Field} says which of them may see it (AD-9). */
public enum Audience {
  /** Our own customers, and whoever is invited to become one. */
  PEOPLE_OF_A_PRACTICE,
  /** Anybody with an account, the Super Admin too, about that own account. */
  ACCOUNT_HOLDER,
  /** Whoever runs the platform. The address is looked up when the email is sent. */
  SUPER_ADMIN,
  /**
   * The Reply Inbox of a practice as it was checked last, and never a newer one that nobody has
   * checked. As above, it is looked up when the email is sent.
   */
  REPLY_INBOX,
  /**
   * Another business, which is no customer of ours and to which a practice writes through us. It
   * learns only what stands in the fields for it, and never whom something is about.
   */
  OUTSIDER,
  /**
   * Whoever signs a form, at an address that somebody of the practice typed. It may be a wrong one,
   * so the email never says whom the form is about.
   */
  SIGNER,
  /**
   * Whoever fills in a form on the public page of a practice, at an address that they typed. It may
   * belong to somebody else, so the email holds nothing else that was typed there.
   */
  PAGE_VISITOR,
  /**
   * Whoever a request is about, or who signed for that person. It can be a wrong address, or a
   * mailbox that others read, so the email says hardly more than that there is a request.
   */
  PRIVATE_PERSON;

  /** Whether the address isn't stored with the email. */
  boolean isAskedLater() {
    return this == SUPER_ADMIN || this == REPLY_INBOX;
  }
}
