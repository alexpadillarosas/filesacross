package com.filesacross.server.access;

import com.filesacross.core.gate.Caller;
import jakarta.enterprise.context.RequestScoped;

/** Who makes this request, as the gate saw it. */
@RequestScoped
public class CurrentCaller {

  private Caller caller = new Caller.Visitor();

  void set(Caller caller) {
    this.caller = caller;
  }

  /** For an endpoint that needs a sign-in. */
  public Caller.Person person() {
    if (caller instanceof Caller.Person person) {
      return person;
    }
    throw new IllegalStateException("This endpoint is open to visitors");
  }
}
