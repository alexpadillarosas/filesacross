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
  /** That one, or any complete session. */
  SAVING_CODES_OR_SIGNED_IN,
  /** Any complete session. */
  SIGNED_IN,
  /** The complete session of a person who belongs to a practice. */
  PERSON_OF_PRACTICE,
  /** The complete session of a Practice Admin. */
  PRACTICE_ADMIN,
  /** The complete session of the Super Admin, who doesn't act in a practice. */
  SUPER_ADMIN,
  /**
   * That of a Practice Admin, or of the Super Admin who acts in the practice. Then the header
   * {@link AccessFilter#HELP} names the entry.
   */
  PRACTICE_ADMIN_OR_SUPPORT,
  /** That of the Super Admin, acting in the practice of the path or in none. */
  SUPER_ADMIN_OR_SUPPORT,
  /** Only that of the Super Admin who acts in a practice. */
  SUPPORT,
  /** Nobody signs in: a visitor's session in the cookie {@link TokenCookie#VISITOR}, for a form. */
  SIGNER,
  /** That one, after the right date of birth. */
  CONFIRMED_SIGNER,
  /**
   * Nobody signs in: an Upload Link that the path names as {@link AccessFilter#LINK}, and that is
   * open in the browser with the cookie {@link TokenCookie#LINK_VISIT}.
   */
  LINK_VISITOR,
  /**
   * Nobody signs in: a public page that the path names as {@link AccessFilter#PAGE}, and that is
   * open in the browser with its own cookie, see {@link PageCookies}.
   */
  PAGE_VISITOR,
  /**
   * Nobody signs in: such a link that has ended since, because the practice got what was sent with
   * it, in a browser whose visit would still go on. The endpoint looks for it itself, and gives
   * everybody else the answer of a link that doesn't exist.
   */
  RELEASED_LINK_VISITOR;

  /** Whether {@link TokenCookie#VISITOR} counts, and not the session of a person. */
  boolean isOfVisitors() {
    return this == SIGNER || this == CONFIRMED_SIGNER;
  }
}
