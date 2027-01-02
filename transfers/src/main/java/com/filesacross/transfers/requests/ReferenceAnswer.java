package com.filesacross.transfers.requests;

import java.time.Instant;

/**
 * What a visitor who typed a Reference hears. Apart from {@link Opened}, it depends only on what
 * they typed and did themselves, and never on whether there is such a Request or what became of it
 * (AD-12). It has answers of its own, because those of {@link LinkAnswer} say more.
 */
public sealed interface ReferenceAnswer {

  /**
   * A code is on its way, if the Reference is right.
   *
   * @param rememberDays for how long a browser can be remembered, or 0 when none is
   */
  record Asked(int rememberDays) implements ReferenceAnswer {}

  /** After the right code, or in a browser that was remembered. It is open there now. */
  record Opened(LinkAnswer.Shown link) implements ReferenceAnswer {}

  /** It can't be a Reference, so it wasn't counted. */
  record NotAReference() implements ReferenceAnswer {}

  /** The ID of the press belongs to something else, so our page didn't send this. */
  record NoPress() implements ReferenceAnswer {}

  /** It has fewer or more than six digits, so it wasn't counted. */
  record NotACode() implements ReferenceAnswer {}

  /**
   * Or it doesn't work any more. That isn't told apart.
   *
   * @param left how many more tries this visitor has
   */
  record WrongCode(int left) implements ReferenceAnswer {}

  /** Too many tries by this visitor. */
  record Blocked(Instant until) implements ReferenceAnswer {}

  /** This visitor pressed for a code often enough. */
  record PressLimit(Instant nextAt) implements ReferenceAnswer {}
}
