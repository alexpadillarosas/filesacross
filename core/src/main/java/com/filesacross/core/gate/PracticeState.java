package com.filesacross.core.gate;

import java.util.Set;
import java.util.UUID;

/**
 * What the gate must know about a practice. It is read again for each request (AD-4).
 *
 * @param checked whether somebody confirmed that it is genuine
 */
public record PracticeState(UUID id, boolean suspended, boolean checked, Set<Product> switchedOn) {

  public PracticeState {
    switchedOn = Set.copyOf(switchedOn);
  }
}
