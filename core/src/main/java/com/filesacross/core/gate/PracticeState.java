package com.filesacross.core.gate;

import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

/**
 * What the gate must know about a practice. It is read again for each request (AD-4).
 *
 * @param checks those that were recorded for exactly the details that the practice has now
 * @param wasChecked whether all of them ever counted, also for earlier details
 */
public record PracticeState(
    UUID id,
    boolean suspended,
    Set<PracticeCheck> checks,
    boolean wasChecked,
    Set<Product> switchedOn) {

  public PracticeState {
    checks = Set.copyOf(checks);
    switchedOn = Set.copyOf(switchedOn);
  }

  /** Why the gate says {@link Decision#PRACTICE_NOT_CHECKED}. Empty for a checked practice. */
  public Set<PracticeCheck> missingChecks() {
    var missing = EnumSet.allOf(PracticeCheck.class);
    missing.removeAll(checks);
    return missing;
  }
}
