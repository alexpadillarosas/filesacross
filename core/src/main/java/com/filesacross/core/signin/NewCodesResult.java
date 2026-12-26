package com.filesacross.core.signin;

/** The answer to a signed-in person who asks for new recovery codes. */
public sealed interface NewCodesResult
    permits NewCodesResult.Made, SignInResult.Refused, SignInResult.AddressBlocked {

  record Made(RecoveryCodes.NewSet set) implements NewCodesResult {}
}
