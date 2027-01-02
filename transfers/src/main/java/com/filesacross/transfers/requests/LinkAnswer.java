package com.filesacross.transfers.requests;

import com.filesacross.core.access.Grants.TimeLeft;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** What a visitor with an Upload Link hears. None of it says anything about the Patient. */
public sealed interface LinkAnswer {

  /**
   * What the page of the link shows.
   *
   * @param link names it in every other call, and is no secret
   * @param practiceName who asks, or null while nobody may know. The same for the next one
   * @param codesSent to send back with the next press for a code
   * @param isCodeOpen whether a code that was sent before still works
   * @param rememberDays for how long a browser can be remembered, or 0 when none is
   * @param isSent whether this call sent a code
   * @param visit the time that is left. Null unless this browser has the link open, after the code
   *     or because it was remembered
   * @param issued what the browser must keep from now on
   * @param isForMissingFile whether the link has become one that is only for adding a missing file,
   *     and works. Nobody without the visit may hear that, because it says that something arrived
   */
  record Shown(
      UUID link,
      LinkState state,
      String practiceName,
      String practicePhone,
      int codesSent,
      boolean isCodeOpen,
      int rememberDays,
      boolean isSent,
      TimeLeft visit,
      Issued issued,
      boolean isForMissingFile)
      implements LinkAnswer {}

  /**
   * New secrets for this link in this browser. Each is null unless this call made one.
   *
   * @param visit until the browser closes
   * @param remembered for as long as the next one says
   */
  record Issued(String visit, String remembered, Duration rememberedFor) {

    static final Issued NOTHING = new Issued(null, null, null);

    /** Never the secrets. */
    @Override
    public String toString() {
      return "Issued";
    }
  }

  /** No link that we know, and the same for whatever is wrong with it. */
  record Unknown() implements LinkAnswer {}

  /** It works no longer, or not now. Opening it again says why. */
  record Changed() implements LinkAnswer {}

  /** No more codes for now. */
  record CodeLimit(Instant nextAt) implements LinkAnswer {}

  /** It has fewer or more than six digits, so it wasn't counted. */
  record NotACode() implements LinkAnswer {}

  /**
   * @param left how many more tries this visitor has
   */
  record WrongCode(int left) implements LinkAnswer {}

  /** No code works any more, or this one was used or ended. */
  record CodeTooOld() implements LinkAnswer {}

  /** Too many wrong ones by this visitor. */
  record Blocked(Instant until) implements LinkAnswer {}
}
