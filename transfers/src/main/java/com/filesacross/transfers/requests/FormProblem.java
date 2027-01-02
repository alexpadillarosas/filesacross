package com.filesacross.transfers.requests;

import java.util.EnumSet;
import java.util.Set;

/**
 * What a Patient says is wrong with the form. Only these, because a free text could say anything.
 */
public enum FormProblem {
  NAME,
  DATE_OF_BIRTH,
  OLD_PRACTICE,
  SOMETHING_ELSE;

  /** Whether it can be right now. A change of something else leaves it as it is. */
  boolean isCorrectedBy(Set<PackPart> changed) {
    return switch (this) {
      case NAME -> changed.contains(PackPart.NAME) || changed.contains(PackPart.PREVIOUS_NAME);
      case DATE_OF_BIRTH -> changed.contains(PackPart.DATE_OF_BIRTH);
      case OLD_PRACTICE -> changed.contains(PackPart.OLD_PRACTICES);
      // The appointment doesn't stand on the form.
      case SOMETHING_ELSE -> !EnumSet.of(PackPart.APPOINTMENT).containsAll(changed);
    };
  }
}
