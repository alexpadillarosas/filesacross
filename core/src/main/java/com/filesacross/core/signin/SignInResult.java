package com.filesacross.core.signin;

import com.filesacross.core.signin.RememberedComputers.Remembered;
import java.util.Optional;

/** The answer to a try to sign in. */
public sealed interface SignInResult {

  /**
   * @param token of the new session, only for the browser's cookie
   * @param computer the new token of this computer, when it is remembered
   */
  record SignedIn(String token, Optional<Remembered> computer) implements SignInResult {}

  /** One answer for every reason, so that it reveals none. */
  record Refused() implements SignInResult, NewCodesResult, NewPasswordResult {}

  /** Too many wrong tries from this address, for whatever accounts. Says nothing about any. */
  record AddressBlocked() implements SignInResult, NewCodesResult, NewPasswordResult {}
}
