package com.filesacross.core.signin;

/** The answer to a try to sign in. */
public sealed interface SignInResult {

  /**
   * @param token of the new session, only for the browser's cookie
   */
  record SignedIn(String token) implements SignInResult {}

  /** One answer for every reason, so that it reveals none. */
  record Refused() implements SignInResult {}

  /** Too many wrong tries from this address, for whatever accounts. Says nothing about any. */
  record AddressBlocked() implements SignInResult {}
}
