package com.filesacross.server.web;

import io.quarkus.arc.ClientProxy;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * Begins the count of {@link CallLimit} anew. All tests call from one address, and most of them
 * stand in the same minute, so together they would reach a limit that none of them is about.
 */
@ApplicationScoped
public class CallsOfVisitors {

  private final CallLimit calls;

  CallsOfVisitors(CallLimit calls) {
    this.calls = calls;
  }

  public void forget() {
    ClientProxy.unwrap(calls).forget();
  }
}
