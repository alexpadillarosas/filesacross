package com.filesacross.core.signin;

import com.filesacross.core.history.Actor;
import java.util.UUID;

/**
 * Who makes a request, and in which session. A change that waits for its turn asks again whether
 * that session is still there, because the person can be reset or removed meanwhile.
 *
 * @param session the hash of its token
 * @param help the entry with which the Super Admin acts in a practice, or null
 */
public record SignedIn(UUID person, byte[] session, UUID help) {

  /**
   * @param token of the session that the request came with
   */
  public static SignedIn with(UUID person, String token) {
    return helping(person, token, null);
  }

  /**
   * @param help the entry that the request named, or null
   */
  public static SignedIn helping(UUID person, String token, UUID help) {
    return new SignedIn(person, SecretToken.hash(token), help);
  }

  /** Whether this is the Super Admin who acts in a practice. */
  public boolean isHelping() {
    return help != null;
  }

  /** What the History says about who changed something. */
  public Actor actor() {
    return isHelping() ? Actor.support(person) : Actor.person(person);
  }
}
