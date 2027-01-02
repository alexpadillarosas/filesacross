package com.filesacross.transfers.requests;

import com.filesacross.core.email.EmailState;
import com.filesacross.core.files.RefusedWhy;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The one place that decides what a Request needs from the people of its practice (AD-14). The
 * lists, the Map, the search, "Needs you" and the page of a Request all show what this says. It
 * asks no database and no clock: {@link RequestRows} finds the facts.
 */
final class TaskReasons {

  /**
   * What is known of one Request at one moment.
   *
   * @param status null when only a later release knows it. Then it needs nothing that we know of
   * @param since when it got its status
   * @param isAboutToLeave whether somebody pressed "Send" and it hasn't left
   * @param lockedAt when its link was locked, or null when it isn't or nobody can unlock it
   * @param news what became of the address, or null
   * @param mark of the address of the Old Practice as it is now, or null
   * @param heldSince when somebody proposed the address that nobody has decided about, or null
   * @param email as in {@link ListedRequest}
   * @param ranOutAt when there was no reminder left, or null
   * @param isPaused whether its reminders are paused now
   * @param askedOn the day of a reminder that the Old Practice chose and that is still to come, or
   *     null
   * @param meanwhile since it was sent
   * @param linkEndsOn as in {@link ListedRequest}, and so is the next one
   * @param canBeExtended whether somebody can give that link more time
   * @param isToBeDecided whether somebody's call about its address waits for a second person
   * @param isTimeToSendOver whether its signature is too old for the first sending
   * @param waitsForOthers whether nothing but a decision about the address is missing before it can
   *     be sent, and somebody must make that first
   * @param isFormReturned whether the Patient said that something in the form is wrong
   * @param form about the newest link to it that was emailed
   * @param aboutAnother the reasons of the files that seemed to be about somebody else
   * @param hasRecord whether the practice has a file of it that somebody can open
   * @param blocked how many of its files nobody gets, because a virus was found in them, without
   *     those that somebody has asked for again
   * @param isRoundWaiting as {@link FilesAsked#WAITS}
   * @param calls to the Patient that nobody has made
   */
  record Facts(
      Status status,
      Instant since,
      boolean isAboutToLeave,
      Instant lockedAt,
      AddressNews news,
      UUID mark,
      Instant heldSince,
      EmailState email,
      Instant ranOutAt,
      boolean isPaused,
      LocalDate askedOn,
      Meanwhile meanwhile,
      LocalDate linkEndsOn,
      boolean isLinkOver,
      boolean canBeExtended,
      boolean isToBeDecided,
      boolean isTimeToSendOver,
      boolean waitsForOthers,
      boolean isFormReturned,
      FormNews form,
      Set<RefusedWhy> aboutAnother,
      boolean hasRecord,
      long blocked,
      boolean isRoundWaiting,
      List<Call> calls) {}

  /** One that somebody must make to the Patient, or to whoever signed. */
  record Call(UUID id, PatientMessage message) {}

  private TaskReasons() {}

  /**
   * In the order of {@link TaskReason}.
   *
   * @param allowed those whose step this person can take now
   */
  static List<Need> of(Facts facts, Set<TaskReason> allowed) {
    var found = new ArrayList<Need>();
    for (var reason : TaskReason.values()) {
      if (allowed.contains(reason)) {
        add(found, reason, facts);
      }
    }
    return List.copyOf(found);
  }

  private static void add(List<Need> found, TaskReason reason, Facts facts) {
    if (reason == TaskReason.TELL_PATIENT) {
      // Also for a Request that has ended: that can be what the Patient must hear.
      for (var call : facts.calls()) {
        var key = Need.call(reason, call.id()).key();
        found.add(new Need(reason, key, null, call.id(), call.message()));
      }
      return;
    }
    if (facts.status() != null && !facts.isAboutToLeave() && is(reason, facts)) {
      found.add(
          switch (reason) {
            case REFUSED, CANNOT_UPLOAD, NOT_COLLECTED -> Need.call(reason, facts.since());
            case LOCKED -> Need.call(reason, facts.lockedAt());
            case CHANGE_PROPOSED -> Need.call(reason, facts.heldSince());
            case ADDRESS_REPLACED, CONFIRMED_AGAIN ->
                Need.call(reason, facts.mark(), facts.since());
            // The ones below can end and come back with the same status. What ended them is there
            // too.
            case EMAIL_RETURNED ->
                Need.call(
                    reason,
                    facts.mark(),
                    facts.since(),
                    facts.meanwhile().reminder(),
                    facts.meanwhile().callEndedAt());
            case RAN_OUT -> Need.call(reason, facts.ranOutAt(), facts.meanwhile().dayChosenAt());
            case NOT_OPENED ->
                Need.call(
                    reason,
                    facts.since(),
                    facts.meanwhile().stopped(),
                    facts.meanwhile().dayChosenAt(),
                    facts.meanwhile().unlockedAt(),
                    facts.meanwhile().lostReminder());
            case RECORD_BLOCKED -> Need.call(reason, facts.since(), facts.blocked());
            case LINK_ENDS -> Need.on(reason, facts.linkEndsOn());
            // No call, so nobody can put it off.
            default -> Need.of(reason);
          });
    }
  }

  private static boolean is(TaskReason reason, Facts facts) {
    var status = facts.status();
    return switch (reason) {
      case REFUSED -> status == Status.REFUSED;
      case CANNOT_UPLOAD -> status == Status.CANNOT_UPLOAD;
      case LOCKED -> facts.lockedAt() != null;
      case CHANGE_PROPOSED -> facts.news() == AddressNews.PROPOSED;
      // While files are checked, nobody can send it again, so there is nothing to phone about. It
      // comes back with them.
      case ADDRESS_REPLACED -> facts.news() == AddressNews.REPLACED && status.canBeSent();
      case CONFIRMED_AGAIN -> facts.news() == AddressNews.CONFIRMED_AGAIN && status.canBeSent();
      case EMAIL_RETURNED -> isEmailReturned(facts);
      // D-109, open: whether the practice also phones after the third day that the Old Practice
      // chose. If so, it is another fact here, beside this one.
      case RAN_OUT -> hasRunOut(facts);
      // Each of the others says better why nobody opened it.
      case NOT_OPENED ->
          status == Status.SENT
              && facts.meanwhile().hasWaited()
              && !facts.isPaused()
              && !facts.isLinkOver()
              && facts.news() == null
              && facts.lockedAt() == null
              && !isEmailReturned(facts)
              && !hasRunOut(facts);
      case RECORD_BLOCKED -> status == Status.RECEIVED && facts.blocked() > 0 && !facts.hasRecord();
      case NOT_COLLECTED -> status == Status.NOT_COLLECTED;
      case FORM_RETURNED -> status == Status.WAITING_FOR_SIGNATURE && facts.isFormReturned();
      case FORM_ADDRESS -> status == Status.WAITING_FOR_SIGNATURE && facts.form().problem() != null;
      case FORM_LOCKED -> status == Status.WAITING_FOR_SIGNATURE && facts.form().isLocked();
      case FORM_UNSIGNED -> status == Status.WAITING_FOR_SIGNATURE && facts.form().endsSoon();
      case FORM_OVER -> status == Status.WAITING_FOR_SIGNATURE && facts.form().isOver();
      // Once the signature is too old, it closes by itself within the hour.
      case TO_SEND ->
          status == Status.READY_TO_SEND && !facts.waitsForOthers() && !facts.isTimeToSendOver();
      case FILE_OF_ANOTHER -> facts.aboutAnother().contains(RefusedWhy.OTHER_PERSON);
      case FILE_OF_SEVERAL -> facts.aboutAnother().contains(RefusedWhy.SEVERAL_PEOPLE);
      case ROUND_WAITS -> facts.isRoundWaiting();
      case RECORD_ARRIVED -> status == Status.RECEIVED && facts.hasRecord();
      case FILE_BLOCKED -> status == Status.RECEIVED && facts.blocked() > 0 && facts.hasRecord();
      // Once it is over, nobody can extend it, and the Request closes by itself within the hour.
      // With news about the address, it must be sent again, and that gives it a new link.
      case LINK_ENDS ->
          facts.linkEndsOn() != null
              && !facts.isLinkOver()
              && facts.canBeExtended()
              && facts.news() == null;
      case TELL_PATIENT, SECOND_CALL, DECIDE_CHANGE -> false; // from elsewhere
    };
  }

  /** While somebody said on which day it goes on, nobody must phone before. */
  private static boolean hasRunOut(Facts facts) {
    return (facts.status() == Status.SENT || facts.status() == Status.OPENED)
        && facts.ranOutAt() != null
        && !facts.isPaused()
        && facts.askedOn() == null
        && !facts.isLinkOver();
  }

  /**
   * One that never left counts too: the Old Practice has nothing, and to wait helps nobody. Once
   * the address is right again, {@link AddressNews} says so, and nobody must ask for it. When
   * somebody phoned about it already, the next step is that of the second person.
   */
  private static boolean isEmailReturned(Facts facts) {
    if (facts.news() == AddressNews.STOPPED) {
      return !facts.isToBeDecided();
    }
    if (facts.status() != Status.SENT || facts.news() != null && facts.news().isAddressRight()) {
      return false;
    }
    return isLost(facts.email());
  }

  /**
   * Whether an email in this state can't arrive any more.
   *
   * @param email or null
   */
  static boolean isLost(EmailState email) {
    return switch (email) {
      case null -> false;
      case RETURNED, NO_MAILBOX, COMPLAINT, NOT_TRIED, FAILED -> true;
      case NOT_SENT, TRYING_AGAIN, SENT, DELIVERED, DELAYED -> false;
    };
  }
}
