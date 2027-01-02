package com.filesacross.core.gate;

/**
 * What each kind of work does in each condition of a practice: the one table of AD-4, with the
 * conditions that exist so far. Later stories add the product that an action belongs to.
 */
public enum Work {
  /** A person's own account, and what the platform does. No condition stops it. */
  NOT_OF_A_PRACTICE(Decision.ALLOWED, Decision.ALLOWED),
  /** Starting something new. */
  NEW(Decision.PRACTICE_SUSPENDED, Decision.PRODUCT_OFF),
  /**
   * Letting it leave the practice, or telling every other practice what to trust. Both need a
   * practice that somebody has checked.
   */
  SENDING(Decision.PRACTICE_SUSPENDED, Decision.PRODUCT_OFF),
  /**
   * Sending again what is open already, for example to another address. It needs the same checks,
   * but it is no new work, so it goes on when the product is switched off.
   */
  SENDING_AGAIN(Decision.PRACTICE_SUSPENDED, Decision.ALLOWED),
  /** Going on with what was started, or changing the practice itself. */
  OPEN(Decision.PRACTICE_SUSPENDED, Decision.ALLOWED),
  /**
   * As {@link #OPEN}, but it shows the practice to visitors, by the name and phone number that were
   * checked last. So somebody must have checked it once.
   */
  SHOWN_TO_VISITORS(Decision.PRACTICE_SUSPENDED, Decision.ALLOWED),
  /**
   * Something new that a visitor begins. It shows the practice as above, so somebody must have
   * checked it once, and it stops with everything else that is new.
   */
  NEW_FROM_VISITORS(Decision.PRACTICE_SUSPENDED, Decision.PRODUCT_OFF),
  CLEAN_UP(Decision.ALLOWED, Decision.ALLOWED);

  private final Decision whenSuspended;
  private final Decision whenSwitchedOff;

  Work(Decision whenSuspended, Decision whenSwitchedOff) {
    this.whenSuspended = whenSuspended;
    this.whenSwitchedOff = whenSwitchedOff;
  }

  /**
   * @param practice or null for whoever belongs to none
   */
  Decision decide(PracticeState practice) {
    if (practice == null) {
      return this == NOT_OF_A_PRACTICE ? Decision.ALLOWED : Decision.NOT_ALLOWED;
    }
    if (practice.suspended()) {
      return whenSuspended;
    }
    // TRANSFERS is the only product so far.
    if (!practice.switchedOn().contains(Product.TRANSFERS) && whenSwitchedOff != Decision.ALLOWED) {
      return whenSwitchedOff;
    }
    var isCheckMissing =
        (this == SENDING || this == SENDING_AGAIN) && !practice.missingChecks().isEmpty()
            || (this == SHOWN_TO_VISITORS || this == NEW_FROM_VISITORS) && !practice.wasChecked();
    return isCheckMissing ? Decision.PRACTICE_NOT_CHECKED : Decision.ALLOWED;
  }
}
