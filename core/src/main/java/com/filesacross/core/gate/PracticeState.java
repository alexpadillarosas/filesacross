package com.filesacross.core.gate;

import java.util.Set;
import java.util.UUID;

/** What the gate must know about a practice. It is read again for each request (AD-4). */
public record PracticeState(UUID id, boolean suspended, Set<Product> switchedOn) {

  public PracticeState {
    switchedOn = Set.copyOf(switchedOn);
  }
}
