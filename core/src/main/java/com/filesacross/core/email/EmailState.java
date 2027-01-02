package com.filesacross.core.email;

/** What happened to an email so far, for whoever waits for its effect. */
public enum EmailState {
  NOT_SENT,
  /** At least one try failed. */
  TRYING_AGAIN,
  /** The provider has it, and nothing more is known. */
  SENT,
  DELIVERED,
  /** The provider couldn't deliver it so far. */
  DELAYED,
  /** The provider never tried. That alone doesn't say whether the address is right. */
  NOT_TRIED,
  /** It came back, and another address may not help. */
  RETURNED,
  NO_MAILBOX,
  /** The person marked it as spam. */
  COMPLAINT,
  /** It could not be sent, and nothing tries it any more. */
  FAILED;

  /** Whether another email to the same address makes no sense. */
  public boolean isHopeless() {
    return this == NO_MAILBOX || this == COMPLAINT;
  }

  /** The name of the state of a row "e" of core.email, or null when there is no such row. */
  public static final String SQL =
      """
      CASE WHEN e.state = 'WAITING' AND e.try_failed THEN 'TRYING_AGAIN'
        WHEN e.state = 'WAITING' THEN 'NOT_SENT'
        WHEN e.state = 'FAILED' THEN 'FAILED'
        WHEN e.state = 'SENT' THEN coalesce(e.report, 'SENT') END\
      """;
}
