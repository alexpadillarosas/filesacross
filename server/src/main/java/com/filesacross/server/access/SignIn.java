package com.filesacross.server.access;

/** The kind of sign-in an endpoint asks for. Later stories add theirs. */
public enum SignIn {
  /** Open to anyone. The answer must hold nothing private. */
  NONE,
  /** The session of the Super Admin, in the cookie of {@link SessionCookie}. */
  SUPER_ADMIN
}
