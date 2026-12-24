package com.filesacross.server.access;

import java.util.List;

/**
 * Every endpoint, written by hand. {@link EndpointTest} finds the real ones by itself and fails
 * when this list differs. {@link AccessTest} tries each one with every role (Q-2). Q-1 will add
 * what each needs to be tried from the wrong practice.
 */
final class EndpointRegistry {

  record Entry(String method, String path, SignIn signIn, List<String> roles) {}

  static final List<Entry> ENTRIES =
      List.of(
          new Entry("POST", "/api/staff/new-app/finish", SignIn.CONNECTING_APP, List.of()),
          new Entry("POST", "/api/staff/new-app/open", SignIn.CONNECTING_APP, List.of()),
          new Entry("POST", "/api/staff/recovery-codes", SignIn.SUPER_ADMIN, List.of()),
          new Entry("POST", "/api/staff/recovery-codes/first", SignIn.SAVING_CODES, List.of()),
          new Entry(
              "POST",
              "/api/staff/recovery-codes/saved",
              SignIn.SAVING_CODES_OR_SUPER_ADMIN,
              List.of()),
          new Entry("GET", "/api/staff/remembered-computers", SignIn.NONE, List.of()),
          new Entry("DELETE", "/api/staff/remembered-computers", SignIn.SUPER_ADMIN, List.of()),
          new Entry("GET", "/api/staff/session", SignIn.ANY_SESSION, List.of()),
          new Entry("POST", "/api/staff/session", SignIn.NONE, List.of()),
          new Entry("DELETE", "/api/staff/session", SignIn.ANY_SESSION, List.of()),
          new Entry("POST", "/api/staff/set-up/open", SignIn.NONE, List.of()),
          new Entry("POST", "/api/staff/set-up/finish", SignIn.NONE, List.of()),
          new Entry("GET", "/api/staff/status", SignIn.NONE, List.of()),
          new Entry("GET", "/api/visitor/status", SignIn.NONE, List.of()));

  private EndpointRegistry() {}
}
