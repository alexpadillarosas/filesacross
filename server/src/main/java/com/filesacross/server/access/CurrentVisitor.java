package com.filesacross.server.access;

import com.filesacross.core.access.Grants;
import jakarta.enterprise.context.RequestScoped;

/** The visitor who makes this request, with what they opened, as the gate saw it. */
@RequestScoped
public class CurrentVisitor {

  private Grants.Visit visit;
  private String token;

  void set(Grants.Visit visit, String token) {
    this.visit = visit;
    this.token = token;
  }

  /** For an endpoint that needs a visitor's session. */
  public Grants.Visit visit() {
    if (visit == null) {
      throw new IllegalStateException("This endpoint needs no visitor's session");
    }
    return visit;
  }

  /** Of the session. */
  public String token() {
    visit();
    return token;
  }
}
