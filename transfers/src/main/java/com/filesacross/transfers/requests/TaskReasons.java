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
   * @param waitedFrom when it was sent, later by all the time in which nobody could open it. Null
   *     when that is certainly not long ago, or when it isn't sent
   * @param waitedLongEnough what was sent then or earlier has waited for its weekdays
   * @param linkEndsOn as in {@link ListedRequest}, and so is the next one
   * @param waitsForOthers whether nothing but a decision about the address is missing before it can
   *     be sent, and somebody must make that first
   * @param isFormReturned whether the Patient said that something in the form is wrong
   * @param form about the newest link to it that was emailed
   * @param aboutAnother the reasons of the files that seemed to be about somebody else
   * @param hasRecord whether the practice has a file of it that somebody can open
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
      Instant waitedFrom,
      Instant waitedLongEnough,
      LocalDate linkEndsOn,
      boolean isLinkOver,
      boolean waitsForOthers,
      boolean isFormReturned,
      FormNews form,
      Set<RefusedWhy> aboutAnother,
      boolean hasRecord,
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
            case REFUSED, CANNOT_UPLOAD, NOT_OPENED -> Need.call(reason, facts.since());
            case LOCKED -> Need.call(reason, facts.lockedAt());
            case CHANGE_PROPOSED -> Need.call(reason, facts.heldSince());
            case ADDRESS_REPLACED, CONFIRMED_AGAIN, EMAIL_RETURNED ->
                Need.call(reason, facts.mark(), facts.since());
            case RAN_OUT -> Need.call(reason, facts.ranOutAt());
            case LINK_ENDS -> Need.on(reason, facts.linkEndsOn());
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
      case RAN_OUT ->
          (status == Status.SENT || status == Status.OPENED)
              && facts.ranOutAt() != null
              && !facts.isLinkOver();
      case NOT_OPENED ->
          status == Status.SENT
              && !facts.isPaused()
              && !facts.isLinkOver()
              && facts.waitedFrom() != null
              && !facts.waitedFrom().isAfter(facts.waitedLongEnough());
      case FORM_RETURNED -> status == Status.WAITING_FOR_SIGNATURE && facts.isFormReturned();
      case FORM_ADDRESS -> status == Status.WAITING_FOR_SIGNATURE && facts.form().problem() != null;
      case FORM_LOCKED -> status == Status.WAITING_FOR_SIGNATURE && facts.form().isLocked();
      case FORM_UNSIGNED -> status == Status.WAITING_FOR_SIGNATURE && facts.form().endsSoon();
      case TO_SEND -> status == Status.READY_TO_SEND && !facts.waitsForOthers();
      case FILE_OF_ANOTHER -> facts.aboutAnother().contains(RefusedWhy.OTHER_PERSON);
      case FILE_OF_SEVERAL -> facts.aboutAnother().contains(RefusedWhy.SEVERAL_PEOPLE);
      case RECORD_ARRIVED -> status == Status.RECEIVED && facts.hasRecord();
      // Once it is over, nobody can extend it, and the Request closes by itself within the hour.
      case LINK_ENDS -> facts.linkEndsOn() != null && !facts.isLinkOver();
      case TELL_PATIENT, SECOND_CALL, DECIDE_CHANGE -> false; // from elsewhere
    };
  }

  /**
   * One that never left counts too: the Old Practice has nothing, and to wait helps nobody. Once
   * the address is right again, {@link AddressNews} says so, and nobody must ask for it.
   */
  private static boolean isEmailReturned(Facts facts) {
    if (facts.news() == AddressNews.STOPPED) {
      return true;
    }
    if (facts.status() != Status.SENT
        || facts.email() == null
        || facts.news() != null && facts.news().isAddressRight()) {
      return false;
    }
    return switch (facts.email()) {
      case RETURNED, NO_MAILBOX, COMPLAINT, NOT_TRIED, FAILED -> true;
      case NOT_SENT, TRYING_AGAIN, SENT, DELIVERED, DELAYED -> false;
    };
  }
}
