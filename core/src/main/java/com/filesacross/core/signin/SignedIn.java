package com.filesacross.core.signin;

import java.util.UUID;

/**
 * Who makes a request, and in which session. A change that waits for its turn asks again whether
 * that session is still there, because the person can be reset or removed meanwhile.
 *
 * @param session the hash of its token
 */
public record SignedIn(UUID person, byte[] session) {

  /**
   * @param token of the session that the request came with
   */
  public static SignedIn with(UUID person, String token) {
    return new SignedIn(person, SecretToken.hash(token));
  }
}
