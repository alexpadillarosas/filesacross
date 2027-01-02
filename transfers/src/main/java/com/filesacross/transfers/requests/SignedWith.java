package com.filesacross.transfers.requests;

/**
 * The Signed Form of one Request. This is the one place that says which one that is (G-25): one on
 * paper is for its own Request alone, and one on a screen for all the others of the SigningPack.
 */
public sealed interface SignedWith {

  record Screen(SigningPack.SignedForm form) implements SignedWith {}

  record Paper(PaperForm form) implements SignedWith {}

  /** Null when nobody signed it here, or nothing says how. */
  static SignedWith of(SigningPack pack, SigningPack.Request request) {
    if (pack.signedForm() != null) {
      return new Screen(pack.signedForm());
    }
    return request.paper() == null ? null : new Paper(request.paper());
  }

  /** Whoever signed for the Patient, or null when that isn't known, or the Patient signed. */
  default WhoSigns.SomeoneElse signer() {
    var who =
        switch (this) {
          case Screen(var form) -> form.who();
          case Paper(var form) -> form.who();
        };
    return who instanceof WhoSigns.SomeoneElse one ? one : null;
  }

  /** What Staff recorded about that person, or null. */
  default SignerCheck check() {
    return switch (this) {
      case Screen(var form) -> form.check();
      case Paper(var form) -> form.check();
    };
  }
}
