package com.filesacross.server.access;

import com.filesacross.core.pages.PublicPages;
import jakarta.enterprise.context.RequestScoped;

/** The visitor who makes this request, with the one public page that it names. */
@RequestScoped
public class CurrentPageVisitor {

  private PublicPages.Visit visit;
  private String token;

  void set(PublicPages.Visit visit, String token) {
    this.visit = visit;
    this.token = token;
  }

  /** For an endpoint that needs a public page that is open in this browser. */
  public PublicPages.Visit visit() {
    if (visit == null) {
      throw new IllegalStateException("This endpoint needs no open page");
    }
    return visit;
  }

  /** Of this browser, for this page alone. */
  public String token() {
    visit();
    return token;
  }
}
