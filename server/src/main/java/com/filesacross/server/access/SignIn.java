package com.filesacross.server.access;

/** The kind of sign-in an endpoint asks for. Later stories add theirs. */
public enum SignIn {
  /** Open to anyone. The answer must hold nothing private. */
  NONE,
  /** Any session in the cookie {@link TokenCookie#SESSION}, also one that misses a step. */
  ANY_SESSION,
  /** Only a session that waits for a new authenticator app. */
  CONNECTING_APP,
  /** Only a session that waits until the recovery codes are saved. */
  SAVING_CODES,
  /** That one, or the complete session of the Super Admin. */
  SAVING_CODES_OR_SUPER_ADMIN,
  /** The complete session of the Super Admin. */
  SUPER_ADMIN
}
