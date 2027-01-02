package com.filesacross.transfers.requests;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * Stands for everything that the lists show of the open Requests of a practice. It is another one
 * as soon as anything of that changes, and says nothing else.
 *
 * <p>It is calculated from all of them each time, which is quick enough to need no counter: the
 * whole question took about 50 ms, with 500 of them as with 2,000 (December 2026, a laptop).
 *
 * @param value a hash, or null when there are too many open ones
 * @param askAgain how long to wait before asking whether it is still the same
 */
public record OpenMark(String value, Duration askAgain) {

  static OpenMark ofTooMany(Duration askAgain) {
    return new OpenMark(null, askAgain);
  }

  /**
   * Only over what is shown. The entry of an Old Practice is shared, so the rest of it would tell
   * that another practice did something with it. The days since then change it at midnight.
   */
  static OpenMark of(List<ListedRequest> open, Duration askAgain) {
    var hash = newHash();
    for (var one : open) {
      var old = one.oldPractice();
      var shown =
          Arrays.asList(
              one.id(),
              one.reference(),
              one.patient(),
              old.id(),
              old.name(),
              old.suburb(),
              old.state(),
              // What the Super Admin decided about it, which every practice sees.
              old.sameAs(),
              old.isRejected(),
              one.namedAs() == null ? null : one.namedAs().name(),
              one.status(),
              one.since(),
              one.days(),
              one.appointment(),
              one.isAboutToLeave(),
              one.email(),
              one.isLocked(),
              one.isOnHold(),
              one.isTwice(),
              // The Map doesn't show these seven, so it loads once more than it has to.
              one.hasNotes(),
              one.addressNews(),
              one.isToSendAgain(),
              one.pausedUntil(),
              one.askedOn(),
              one.linkEndsOn(),
              one.isLinkOver());
      hash.update(shown.toString().getBytes(StandardCharsets.UTF_8));
    }
    return new OpenMark(
        Base64.getUrlEncoder().withoutPadding().encodeToString(hash.digest()), askAgain);
  }

  private static MessageDigest newHash() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e); // every Java has it
    }
  }
}
