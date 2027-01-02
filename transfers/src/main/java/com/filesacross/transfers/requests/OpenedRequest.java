package com.filesacross.transfers.requests;

import com.filesacross.core.email.EmailState;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.history.History;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.UUID;

/**
 * One Request with everything that its page shows.
 *
 * @param pack with what the Patient signs, and the other Requests of the same signature
 * @param since when it got its status
 * @param days since then, by the calendar of the practice
 * @param closing what Staff said when they closed it, or null
 * @param reopening whether it can be opened again, or null unless it is closed
 * @param stop what to know before ending it, or null when it can't be ended here
 * @param arrival what the Patient, or whoever signed, hears when somebody confirms that all has
 *     arrived, or records that it arrived another way, or null when nobody can now
 * @param told what became of telling the Old Practice that Staff ended it, or that its Record
 *     arrived another way, or null when it isn't ended like this or nobody had to be told
 * @param wasBeingChecked whether Staff ended it like this while files that had arrived weren't
 *     released yet. Those are deleted
 * @param arriving what to know before recording that its Record arrived another way, or null when
 *     that isn't possible
 * @param otherArrival how it arrived, when that completed the Request, or null
 * @param sentOthers the other Requests of the same signature that were sent and that Staff can
 *     still end. Each has a link of its own that goes on
 * @param sending what sending it needs, or null when it can't be sent now
 * @param sent what became of it since it was sent, or null when it never was
 * @param checked what is known of the files while they are checked, or null
 * @param received what the practice got, while nobody has done anything with it, or null
 * @param rounds what the practice still has of what it got, in every status, the newest first.
 *     Whoever opens a Request may also download: already the name of a file can say a lot
 * @param confirmed who confirmed that all files belong to the right Patient, or null unless that
 *     completed the Request
 * @param ended what was deleted because its time was over, the last first. Empty once the Request
 *     is Complete
 * @param askingForMore what asking for more files needs, or null when nobody can ask in this status
 * @param askedFiles what was asked for before, the newest first
 * @param notAccepted what to know when none of them was accepted, until it sends others, or null
 * @param deleted what to know when they were deleted for another reason, until then, or null
 * @param takenBack {@link ReturnedWhy#NOT_THEIRS} or {@link ReturnedWhy#CANCELLED}, when that is
 *     why what was sent isn't any more, until something is sent again, or null
 * @param refusedToo how many of those weren't accepted before the Old Practice said of the last one
 *     that it is somebody else's, for each reason
 * @param perhapsWrong how many files seemed to be about somebody else, or about others, too, and
 *     that is still open, for each of the two reasons. Also before anything was sent
 * @param answers what the Old Practice answered, the newest first
 * @param resume what to know before letting the Old Practice go on, or null when nothing stops it
 * @param linkTime how long its link works, or null unless it waits for the Old Practice
 * @param lastEmail of the form, or null when it was never emailed or nothing waits for a signature
 * @param history the first part
 * @param notes the first part
 * @param waiting what it needs from whoever asks
 */
public record OpenedRequest(
    SigningPack.Request request,
    SigningPack pack,
    Instant since,
    long days,
    StaffClosing closing,
    Reopen reopening,
    Stop stop,
    PatientMessages.Told arrival,
    EndNotices.Told told,
    boolean wasBeingChecked,
    Arriving arriving,
    OtherArrival otherArrival,
    List<SigningPack.Request> sentOthers,
    Sending sending,
    Sent sent,
    Checked checked,
    Received received,
    Adding adding,
    List<RecordDownloads.Round> rounds,
    Confirmed confirmed,
    List<History.EndedFiles> ended,
    AskingForMore askingForMore,
    List<AskedFiles> askedFiles,
    NotAccepted notAccepted,
    Deleted deleted,
    ReturnedWhy takenBack,
    SortedMap<RefusedWhy, Integer> refusedToo,
    SortedMap<RefusedWhy, Integer> perhapsWrong,
    List<GivenAnswer> answers,
    Resume resume,
    LinkTime linkTime,
    LastEmail lastEmail,
    HistoryPart history,
    NotesPart notes,
    Waiting waiting) {

  /**
   * What waits for whoever asks, for "What to do".
   *
   * @param versions of the calls, as {@link Needs#version} gives them, for each side that has one
   * @param callName of the Patient, or of whoever signed. Null without such a call, and when
   *     nothing says who signed
   * @param isSigner whether that is somebody else than the Patient
   * @param isStillToSign as {@link PatientContact.Found} says it
   * @param phone of that person, or null when none is known. That of the Old Practice stands with
   *     its entry
   * @param firstDay for "Call again on", by the calendar of the practice
   * @param practiceName what emails call it, for what Staff say on the phone
   */
  public record Waiting(
      Needs needs,
      Map<CallAbout, String> versions,
      String callName,
      boolean isSigner,
      boolean isStillToSign,
      String phone,
      LocalDate firstDay,
      LocalDate lastDay,
      String practiceName) {

    /** Never the name or the number, because this can get into a log. */
    @Override
    public String toString() {
      return "Waiting " + needs;
    }
  }

  /**
   * @param form as {@link FormProgress.Emailed} names it
   * @param isOffered whether another one can go to the same address: nothing went wrong with it,
   *     and whoever signs and the Patient's own address are as they were
   */
  public record LastEmail(UUID form, String address, boolean isOffered) {}

  /**
   * @param others how many other Requests of the same signature go on
   * @param keptDays how long it stays when it ends unsigned. Afterwards it is deleted
   * @param canWithdraw false when only closing it is possible
   * @param telling what the Old Practice will hear
   * @param onWithdrawal what the Patient, or whoever signed, hears when it is withdrawn now, or
   *     null when only closing it is possible
   * @param onClosing the same when Staff close it
   * @param reopening whether it can be opened again when Staff close it now
   */
  public record Stop(
      int others,
      int keptDays,
      boolean canWithdraw,
      EndNotices.Telling telling,
      PatientMessages.Told onWithdrawal,
      PatientMessages.Told onClosing,
      Reopen reopening) {}

  /**
   * @param telling what the Old Practice will hear
   * @param earlier what became of telling it before, when it hears nothing now. Null otherwise, and
   *     when it never got the Request
   * @param heldUntil the day on which the last files are deleted that the practice has and that
   *     nobody has confirmed. Until then, nothing can be recorded. Null when there are none
   */
  public record Arriving(EndNotices.Telling telling, EndNotices.Told earlier, LocalDate heldUntil) {

    boolean isPossible() {
      return heldUntil == null;
    }
  }

  /**
   * @param route null when only a later release knows it
   * @param by the name as it is now, also of somebody who left, or null without one
   * @param isToldOfEnd whether what the Old Practice was told is about an end before it, and not
   *     about this
   */
  public record OtherArrival(Route route, Instant at, String by, boolean isToldOfEnd) {}

  /**
   * Days are by the calendar of the practice. Either {@code to} or {@code why} is null.
   *
   * @param to where it goes back to, or null when it can't be opened
   * @param day on which its signature is or was too old, or else on which it is deleted. Null when
   *     there is none, or none yet
   * @param othersWait whether others of the form still wait for the signature. Once they are
   *     signed, this one can't be opened any more
   * @param why it can't be opened, or null
   * @param other the one that goes to the same Old Practice, or null for every other reason
   * @param otherReference of that one
   */
  public record Reopen(
      Status to,
      LocalDate day,
      boolean othersWait,
      NotReopened why,
      UUID other,
      String otherReference) {

    static Reopen of(Reopening rule, SigningPack pack, UUID request, ZoneId zone) {
      return switch (rule) {
        case Reopening.Possible(var to, var until) ->
            new Reopen(
                to,
                dayOf(until, zone),
                to == Status.WAITING_FOR_SIGNATURE
                    && pack.requests().stream()
                        .anyMatch(other ->
                            !other.id().equals(request)
                                && other.status() == Status.WAITING_FOR_SIGNATURE),
                null,
                null,
                null);
        case Reopening.Refused(var why, var until, var other) ->
            new Reopen(
                null,
                dayOf(until, zone),
                false,
                why,
                other == null ? null : other.id(),
                other == null ? null : other.reference());
      };
    }

    private static LocalDate dayOf(Instant moment, ZoneId zone) {
      return moment == null ? null : LocalDate.ofInstant(moment, zone);
    }
  }

  /**
   * @param version goes up with each "Send", each "Undo" and when it wasn't sent after all, so that
   *     an older page is noticed
   * @param address the confirmed one of the Old Practice, or null when it has none that can be used
   * @param confirmedOn the day of that, or null when it isn't known. Never who or which practice
   * @param missing why it can't be sent now, what to do first at the beginning. Empty when it can
   * @param isUrgent what was chosen the last time, but not for one that was sent already, where
   *     somebody must choose it again
   * @param pending null unless somebody pressed "Send" and it hasn't left
   * @param notSent why it wasn't sent after somebody had pressed, or null
   * @param others open Requests of the practice for the same Patient to the same Old Practice, of
   *     other signatures
   * @param isUploadOn whether the Old Practice can have added files that it hasn't sent. Those are
   *     deleted when the Request is sent again. It says nothing about whether there are any
   */
  public record Sending(
      int version,
      String address,
      LocalDate confirmedOn,
      List<NotSent> missing,
      boolean isUrgent,
      Pending pending,
      NotSent notSent,
      List<ExistingRequest> others,
      boolean isUploadOn) {}

  /**
   * @param questions about how many files the Old Practice must say something
   * @param told what became of the email that asks, or null as long as none was due
   */
  public record Checked(Instant sentAt, int questions, EndNotices.Told told) {}

  /**
   * The Old Practice left a file out and can add it now, or did and it is being checked. Nothing
   * here says anything about a file that isn't sent.
   *
   * @param until the last time for it. Null once it is over
   * @param stopped {@link LinkState#LOCKED} or {@link LinkState#ON_HOLD} when nobody can use the
   *     link until that ends, or null
   * @param sentAt when what is being checked was sent, or null without that
   * @param files how many of those there are
   * @param missing how many were left out the last time that something arrived
   * @param isLost whether files were sent that the practice never gets, because their link ended
   */
  public record Adding(
      LastTime until, LinkState stopped, Instant sentAt, int files, int missing, boolean isLost) {}

  /**
   * @param files how many
   * @param leftOut how many the Old Practice left out, for each reason. Empty when nothing is
   *     missing. Null is a reason that only a later release knows
   */
  public record Received(Instant at, int files, SortedMap<RefusedWhy, Integer> leftOut) {}

  /**
   * @param by the name as it is now, also of somebody who left, or null without one
   */
  public record Confirmed(Instant at, String by) {}

  /**
   * @param newest the last that the practice got, or null when it got nothing here. It is sent
   *     back, so that nobody asks who hasn't seen what came
   * @param address the confirmed one of the Old Practice, or null when it has none that can be used
   * @param confirmedOn the day of that, or null when it isn't known
   * @param missing why nobody can ask now, what to do first at the beginning. Empty when they can
   * @param others as in {@link Sending}
   * @param isLastTime whether its signature is too old to open it again when a link that is made
   *     now ends. Then it is closed for good when nothing comes
   */
  public record AskingForMore(
      UUID newest,
      String address,
      LocalDate confirmedOn,
      List<NotSent> missing,
      List<ExistingRequest> others,
      boolean isLastTime) {}

  /**
   * @param press that it came with, so that a page whose answer was lost finds its own
   * @param by the name as it is now, or null without one
   * @param isOpen whether nothing has come for it yet. Only the newest can be open
   */
  public record AskedFiles(
      UUID id, UUID press, String by, Instant at, String message, boolean isOpen) {

    /** Never the message, because this can get into a log. */
    @Override
    public String toString() {
      return "Asked " + id;
    }
  }

  /**
   * @param reasons how many files for each one, of all that were sent. Never a name
   * @param told what became of the email about it
   */
  public record NotAccepted(SortedMap<RefusedWhy, Integer> reasons, EndNotices.Told told) {}

  /**
   * @param why {@link ReturnedWhy#NO_ANSWER} or {@link ReturnedWhy#NOT_CHECKED}
   * @param told as above
   */
  public record Deleted(ReturnedWhy why, EndNotices.Told told) {}

  /**
   * @param by the name of whoever pressed, or null without one
   * @param left until it leaves. A little later it has really left, and until then it can be undone
   */
  public record Pending(String by, String address, Duration left) {}

  /**
   * @param until when the link of the Old Practice is or was over, or null when it has none
   * @param link what that link is good for. With one that ended, going on would help nobody
   */
  public record Resume(Instant until, LinkState link) {}

  /**
   * @param until when its time is or was over, with what was added until now
   * @param untilDay the same by the calendar of the practice, as an email names it
   * @param moves how often that moved, so that an older page is noticed
   * @param extendedTo the last day when somebody gives it more time now, by the same calendar, or
   *     null when nobody can
   * @param isLast whether nobody can give it more time once more after that
   * @param isOnHold whether its end still moves, because nobody can use it at the moment
   * @param why nobody can give it more time, or null
   */
  public record LinkTime(
      Instant until,
      LocalDate untilDay,
      int moves,
      LocalDate extendedTo,
      boolean isLast,
      boolean isOnHold,
      NoExtension why) {}

  /**
   * @param address that it went to
   * @param isUrgent whether the last one that left was. Never what somebody chose for a sending
   *     that was undone or stopped
   * @param email what is known of the email that brought it, or of the reminder of the next one
   * @param remindedOn the day at the Old Practice of the newest reminder that has left, when the
   *     email that brought the Request never arrived. Otherwise null
   * @param lockedAt when its link was locked after too many wrong codes, or null
   * @param news what became of the address, or null when it is still right
   * @param reminders how it stands with them, or null when none can come in this status and no
   *     pause lasts that goes on afterwards
   * @param earlier every other time that it was sent, the newest first
   */
  public record Sent(
      String address,
      boolean isUrgent,
      EmailState email,
      LocalDate remindedOn,
      Instant lockedAt,
      AddressNews news,
      Reminders reminders,
      List<EarlierSending> earlier) {}

  /**
   * @param sent so many have left since it was sent the last time, without what the Old Practice
   *     asked for
   * @param most so many the practice wants
   * @param lastAt when the last one was made, of either kind, or null. It leaves on the same day,
   *     or never
   * @param nextOn the day at the Old Practice of the next one, or on which they count as run out.
   *     Null when that isn't known. It can be later, and nobody learns why
   * @param why no other one comes, or none now. Null when the next one comes on that day
   * @param pausedUntil the day at the Old Practice on which they go on, or null when it isn't ahead
   * @param pauseReason in the words of Staff, or null without one or when they aren't paused
   * @param askedOn the day that the Old Practice chose for one, or null once that has left
   * @param firstDay for a pause, or null when none is possible. As with the next one
   * @param lastDay the link can need to be extended for it
   * @param linkWorks whether the link can be used now
   * @param goOn whether usual ones follow after a pause, perhaps with a longer link. Null when none
   *     can come in this status
   */
  public record Reminders(
      int sent,
      int most,
      Instant lastAt,
      LocalDate nextOn,
      NoReminder why,
      LocalDate pausedUntil,
      String pauseReason,
      LocalDate askedOn,
      LocalDate firstDay,
      LocalDate lastDay,
      boolean linkWorks,
      Boolean goOn) {

    /** Never the reason, because this can get into a log. */
    @Override
    public String toString() {
      return "Reminders " + sent + " " + most + " " + why;
    }
  }

  /**
   * @param email what is known of its email now. Reports about it can still come. Null when the
   *     email never left before the Request was sent again
   */
  public record EarlierSending(String address, Instant at, EmailState email) {}
}
