package com.filesacross.server.access;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;

/** An endpoint whose author forgot {@link Access}. It exists only in tests. */
@Path("/api/staff/undeclared")
public class UndeclaredResource {

  static boolean reached;

  @GET
  public String undeclared() {
    reached = true;
    return "reached";
  }
}
