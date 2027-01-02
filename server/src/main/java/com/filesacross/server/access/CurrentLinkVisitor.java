package com.filesacross.server.access;

import com.filesacross.transfers.requests.RequestLinks;
import jakarta.enterprise.context.RequestScoped;

/** The visitor who makes this request, with the one Request that it names, as the gate saw it. */
@RequestScoped
public class CurrentLinkVisitor {

  private RequestLinks.OpenVisit visit;
  private String token;

  void set(RequestLinks.OpenVisit visit, String token) {
    this.visit = visit;
    this.token = token;
  }

  /** For an endpoint that needs a link that is open in this browser. */
  public RequestLinks.OpenVisit visit() {
    if (visit == null) {
      throw new IllegalStateException("This endpoint needs no open link");
    }
    return visit;
  }

  /** Of this browser, for this link. */
  public String token() {
    visit();
    return token;
  }
}
