package com.filesacross.core.gate;

/**
 * The gate said no while the work was already under way: what somebody may do changed while the
 * request waited for its turn. It undoes everything that the transaction did.
 */
public class RefusedException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final Decision decision;

  public RefusedException(Decision decision) {
    super(decision.name());
    this.decision = decision;
  }

  public Decision decision() {
    return decision;
  }
}
