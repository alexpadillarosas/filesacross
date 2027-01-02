package com.filesacross.transfers.requests;

import com.filesacross.core.gate.Decision;
import java.util.List;
import java.util.stream.Stream;

/**
 * Why a Request can't be sent, or wasn't after somebody had pressed "Send". Everything in {@link
 * MissingForSending} with the same name, and what else can stop it.
 */
public enum NotSent {
  SIGNATURE_TOO_OLD,
  NEW_SIGNATURE,
  PATIENT_CHECK,
  SIGNER_CHECK,
  ADDRESS,
  SECOND_PERSON,
  POSSIBLE_DUPLICATE,
  ADDRESS_STOPPED,
  CHANGE_PROPOSED,
  MERGED,
  TWICE_IN_FORM,
  REJECTED,
  /** The Old Practice has another confirmed address than the one that the person saw. */
  ADDRESS_CHANGED,
  PRACTICE_SUSPENDED,
  /** The practice must be checked, perhaps again. */
  PRACTICE_NOT_CHECKED,
  /** Transfers are switched off for the practice. */
  PRODUCT_OFF,
  /** Whoever pressed isn't in the practice any more, or their sign-in was reset. */
  SENDER_LEFT,
  /** Every try failed, by a fault of ours. Nothing is wrong with the Request. */
  OUR_FAULT;

  static NotSent of(MissingForSending missing) {
    return valueOf(missing.name());
  }

  /**
   * Everything that is missing, what to do first at the beginning. What the gate says is about the
   * practice, and comes last, because it can take days.
   */
  static List<NotSent> all(SendingConditions conditions, Decision decision) {
    var refused = of(decision);
    return Stream.concat(conditions.missing().stream().map(NotSent::of), Stream.ofNullable(refused))
        .toList();
  }

  /** Why the gate says no, or null when it doesn't. */
  static NotSent of(Decision decision) {
    return switch (decision) {
      case ALLOWED -> null;
      case PRACTICE_SUSPENDED -> PRACTICE_SUSPENDED;
      case PRACTICE_NOT_CHECKED -> PRACTICE_NOT_CHECKED;
      case PRODUCT_OFF -> PRODUCT_OFF;
      default -> SENDER_LEFT;
    };
  }
}
