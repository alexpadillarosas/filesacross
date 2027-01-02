package com.filesacross.transfers.requests;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * Stands for everything that the lists show of the open Requests of a practice. It is another one
 * as soon as anything of that changes, and says nothing else.
 *
 * <p>It is calculated from all of them each time, which is quick enough to need no counter: the
 * whole question took about 0.1 seconds with 2,000 of them (January 2027, a small server).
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
              one.isLinkOver(),
              // What is added changes no status. Only an open page of the Request shows it.
              one.newestRound(),
              one.addedAt(),
              // Both show the first one, and only the list the day.
              one.needs().isAction(),
              one.needs().callAgainOn());
      hash.update(shown.toString().getBytes(StandardCharsets.UTF_8));
    }
    return of(hash, askAgain);
  }

  /**
   * Over everything that the rows show, and nothing else. So midnight, a third weekday and another
   * role change it by themselves, and no key of a call is in it.
   */
  static OpenMark ofTasks(List<Task> tasks, LocalDate today, Duration askAgain) {
    var hash = newHash();
    hash.update(today.toString().getBytes(StandardCharsets.UTF_8));
    for (var one : tasks) {
      var old = one.oldPractice();
      var shown =
          Arrays.asList(
              one.id(),
              one.step(),
              one.isCall(),
              one.reference(),
              one.patient(),
              old.id(),
              old.name(),
              old.suburb(),
              old.state(),
              old.sameAs(),
              old.isRejected(),
              one.callName(),
              one.isSigner(),
              one.isStillToSign(),
              one.phone(),
              one.reasons().stream()
                  .map(need -> Arrays.asList(need.reason(), need.day(), need.message()))
                  .toList(),
              one.isUrgent(),
              one.appointment());
      hash.update(shown.toString().getBytes(StandardCharsets.UTF_8));
    }
    return of(hash, askAgain);
  }

  private static OpenMark of(MessageDigest hash, Duration askAgain) {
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
