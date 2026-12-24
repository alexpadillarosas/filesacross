package com.filesacross.server.access;

import java.util.List;

/**
 * Every endpoint, written by hand. {@link EndpointTest} finds the real ones by itself and fails
 * when this list differs. Q-1 and Q-2 will add what each endpoint needs to be tried from the wrong
 * practice and with each role.
 */
final class EndpointRegistry {

  record Entry(String method, String path, SignIn signIn, List<String> roles) {}

  static final List<Entry> ENTRIES =
      List.of(
          new Entry("GET", "/api/staff/status", SignIn.NONE, List.of()),
          new Entry("GET", "/api/visitor/status", SignIn.NONE, List.of()));

  private EndpointRegistry() {}
}
