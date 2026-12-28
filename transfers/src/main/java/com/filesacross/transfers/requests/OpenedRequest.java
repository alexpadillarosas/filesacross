package com.filesacross.transfers.requests;

import com.filesacross.core.email.EmailState;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * One Request with everything that its page shows.
 *
 * @param pack with what the Patient signs, and the other Requests of the same signature
 * @param since when it got its status
 * @param days since then, by the calendar of the practice
 * @param closing what Staff said when they closed it, or null
 * @param stop what to know before ending it, or null when it can't be ended here
 * @param sending what sending it needs, or null when it isn't ready to be sent
 * @param sent what became of it since it was sent, or null when it never was
 * @param history the first part
 */
public record OpenedRequest(
    SigningPack.Request request,
    SigningPack pack,
    Instant since,
    long days,
    StaffClosing closing,
    Stop stop,
    Sending sending,
    Sent sent,
    HistoryPart history) {

  /**
   * @param others how many other Requests of the same signature go on
   * @param keptDays how long it stays when it ends unsigned. Afterwards it is deleted
   */
  public record Stop(int others, int keptDays) {}

  /**
   * @param version goes up with each "Send", each "Undo" and when it wasn't sent after all, so that
   *     an older page is noticed
   * @param address the confirmed one of the Old Practice, or null when it has none that can be used
   * @param missing why it can't be sent now, what to do first at the beginning. Empty when it can
   * @param isUrgent what was chosen the last time
   * @param pending null unless somebody pressed "Send" and it hasn't left
   * @param notSent why it wasn't sent after somebody had pressed, or null
   * @param others open Requests of the practice for the same Patient to the same Old Practice, of
   *     other signatures
   */
  public record Sending(
      int version,
      String address,
      List<NotSent> missing,
      boolean isUrgent,
      Pending pending,
      NotSent notSent,
      List<ExistingRequest> others) {}

  /**
   * @param by the name of whoever pressed, or null without one
   * @param left until it leaves. A little later it has really left, and until then it can be undone
   */
  public record Pending(String by, String address, Duration left) {}

  /**
   * @param address that it went to
   * @param email what is known of the newest email about it
   * @param lockedAt when its link was locked after too many wrong codes, or null
   */
  public record Sent(String address, boolean isUrgent, EmailState email, Instant lockedAt) {}
}
