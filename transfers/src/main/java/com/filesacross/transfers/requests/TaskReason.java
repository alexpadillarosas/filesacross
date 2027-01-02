package com.filesacross.transfers.requests;

import com.filesacross.core.gate.Action;

/**
 * Why something waits for the people of a practice (FR-21). The order is that of the reasons in a
 * row, and the first one gives the row its next step. {@link TaskReasons} says when each is there,
 * and nothing else does.
 *
 * <p>A reason is here only when something in this release can bring it. A later story adds its own:
 * a value here, its line in {@link TaskReasons}, its words in the staff app, and its way on and off
 * the list in TaskWays of the tests. Without one of them, nothing builds.
 */
public enum TaskReason {
  // Calls to the Old Practice.
  REFUSED(TaskStep.PHONE_OLD_PRACTICE, Action.CHOOSE_CALL_AGAIN),
  CANNOT_UPLOAD(TaskStep.PHONE_OLD_PRACTICE, Action.CHOOSE_CALL_AGAIN),
  LOCKED(TaskStep.PHONE_OLD_PRACTICE, Action.CHOOSE_CALL_AGAIN),
  CHANGE_PROPOSED(TaskStep.PHONE_OLD_PRACTICE, Action.CHOOSE_CALL_AGAIN),
  ADDRESS_REPLACED(TaskStep.PHONE_OLD_PRACTICE, Action.SEND_REQUEST_AGAIN),
  CONFIRMED_AGAIN(TaskStep.PHONE_OLD_PRACTICE, Action.SEND_REQUEST_AGAIN),
  EMAIL_RETURNED(TaskStep.PHONE_OLD_PRACTICE, Action.CHOOSE_CALL_AGAIN),
  RAN_OUT(TaskStep.PHONE_OLD_PRACTICE, Action.CHOOSE_CALL_AGAIN),
  NOT_OPENED(TaskStep.PHONE_OLD_PRACTICE, Action.CHOOSE_CALL_AGAIN),
  /** Every file that came was blocked, so there is nothing to open. */
  RECORD_BLOCKED(TaskStep.PHONE_OLD_PRACTICE, Action.CHOOSE_CALL_AGAIN),
  /** They were deleted, because nobody confirmed them in time. */
  NOT_COLLECTED(TaskStep.PHONE_OLD_PRACTICE, Action.CHOOSE_CALL_AGAIN),
  /** A call to the Patient, or to whoever signed. One for each {@link PatientMessage}. */
  TELL_PATIENT(TaskStep.PHONE_PATIENT, Action.END_CALL_TO_PERSON),
  // About the form, and so about every Request of it.
  FORM_RETURNED(TaskStep.CORRECT_FORM, Action.CHANGE_REQUEST),
  FORM_ADDRESS(TaskStep.SEND_FORM_AGAIN, Action.EMAIL_FORM),
  FORM_LOCKED(TaskStep.SEND_FORM_AGAIN, Action.EMAIL_FORM),
  FORM_UNSIGNED(TaskStep.SEND_FORM_AGAIN, Action.EMAIL_FORM),
  /** As above, once the emailed link is over. */
  FORM_OVER(TaskStep.SEND_FORM_AGAIN, Action.EMAIL_FORM),
  TO_SEND(TaskStep.CHECK_AND_SEND, Action.SEND_REQUEST),
  FILE_OF_ANOTHER(TaskStep.COMPARE_DETAILS, Action.SEE_REQUEST),
  FILE_OF_SEVERAL(TaskStep.COMPARE_DETAILS, Action.SEE_REQUEST),
  /** Files were blocked, and something was in the way of asking for the right ones. */
  ROUND_WAITS(TaskStep.ASK_FOR_RIGHT_FILES, Action.SEND_REQUEST_AGAIN),
  RECORD_ARRIVED(TaskStep.OPEN_RECORD, Action.DOWNLOAD_RECORD),
  /** Some of the files. {@link #RECORD_BLOCKED} is there for all of them. */
  FILE_BLOCKED(TaskStep.OPEN_RECORD, Action.DOWNLOAD_RECORD),
  LINK_ENDS(TaskStep.EXTEND_LINK, Action.EXTEND_LINK),
  // About an Old Practice and no Request. NeedsYou asks for these two.
  SECOND_CALL(TaskStep.CHECK_ADDRESS, Action.DECIDE_SHARED_ENTRY_CALL),
  DECIDE_CHANGE(TaskStep.DECIDE_CHANGE, Action.DECIDE_SHARED_ENTRY_CHANGE);

  private final TaskStep step;
  private final Action action;

  TaskReason(TaskStep step, Action action) {
    this.step = step;
    this.action = action;
  }

  public TaskStep step() {
    return step;
  }

  /** What the gate must allow somebody, so that the step isn't refused. */
  Action action() {
    return action;
  }

  /** Whom to phone, or null when it is no call. */
  public CallAbout call() {
    return switch (step) {
      case PHONE_OLD_PRACTICE -> CallAbout.OLD_PRACTICE;
      case PHONE_PATIENT -> CallAbout.PATIENT;
      default -> null;
    };
  }

  /** Whether all Requests of one form have it together, so that it is one task for all of them. */
  boolean isOfForm() {
    return step == TaskStep.CORRECT_FORM || step == TaskStep.SEND_FORM_AGAIN;
  }
}
