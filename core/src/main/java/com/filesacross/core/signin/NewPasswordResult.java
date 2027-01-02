package com.filesacross.core.signin;

import java.time.Instant;

/** The answer to a signed-in person who changes the password. */
public sealed interface NewPasswordResult
    permits NewPasswordResult.Changed,
        NewPasswordResult.TooShort,
        NewPasswordResult.TooLong,
        NewPasswordResult.SameAsBefore,
        NewPasswordResult.Limit,
        SignInResult.Refused,
        SignInResult.AddressBlocked {

  /** The session that asked for it stays, and every other one has ended. */
  record Changed() implements NewPasswordResult {}

  /** The new one. Nothing else was looked at. */
  record TooShort() implements NewPasswordResult {}

  record TooLong() implements NewPasswordResult {}

  /** The new one is the present one. Only after that one and the code were right. */
  record SameAsBefore() implements NewPasswordResult {}

  /**
   * Too many changes within a day. Nothing else was looked at.
   *
   * @param nextAt when the next one is possible
   */
  record Limit(Instant nextAt) implements NewPasswordResult {}
}
