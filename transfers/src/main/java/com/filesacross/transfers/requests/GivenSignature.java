package com.filesacross.transfers.requests;

import com.filesacross.core.names.TypedName;
import java.util.EnumSet;
import java.util.Set;

/**
 * What a visitor sends to sign. Nothing else of the form ever comes from there, and the text is
 * made anew from it.
 *
 * @param who signs or helps, exactly as it was typed for the text that was on the screen
 * @param fingerprint of that text
 * @param isConfirmed the answer to "Is this right?"
 * @param drawing null when the name was typed
 * @param typedName null when it was drawn
 * @param isTicked whether the typed name is said to be the signature
 */
public record GivenSignature(
    WhoSigns.Typed who,
    String fingerprint,
    boolean isConfirmed,
    SigningMethod method,
    DrawnSignature drawing,
    String typedName,
    boolean isTicked) {

  public GivenSignature {
    if ((method == SigningMethod.DRAWN) != (drawing != null)
        || (method == SigningMethod.TYPED) != (typedName != null)) {
      throw new IllegalArgumentException("A signature is either drawn or typed");
    }
    typedName = typedName == null ? null : TypedName.clean(typedName);
  }

  /** How it is compared with the name of whoever signs. Only the database can say that. */
  @FunctionalInterface
  interface Names<E extends Exception> {
    boolean isSame(String typed) throws E;
  }

  /** Everything that is missing, so that all of it can be said at once. */
  <E extends Exception> Set<WrongSignature> wrong(Names<E> names) throws E {
    var wrong = EnumSet.noneOf(WrongSignature.class);
    if (!isConfirmed) {
      wrong.add(WrongSignature.NOT_CONFIRMED);
    }
    if (method == SigningMethod.DRAWN) {
      if (!drawing.isDrawn()) {
        wrong.add(WrongSignature.NOT_DRAWN);
      }
      return wrong;
    }
    if (TypedName.isMissing(typedName)) {
      wrong.add(WrongSignature.NAME_MISSING);
    } else if (TypedName.isTooLong(typedName) || !names.isSame(typedName)) {
      wrong.add(WrongSignature.OTHER_NAME);
    }
    if (!isTicked) {
      wrong.add(WrongSignature.NOT_TICKED);
    }
    return wrong;
  }
}
