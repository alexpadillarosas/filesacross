package com.filesacross.core.practices;

import com.filesacross.core.practices.Practices.Practice;
import java.util.List;

/** What came of a form for a new practice. */
public sealed interface NewPracticeResult {

  /** Also when the same form was sent before. Then this is the practice that it created. */
  record Created(Practice practice) implements NewPracticeResult {}

  record NameMissing() implements NewPracticeResult {}

  record NameTooLong() implements NewPracticeResult {}

  record AbnWrong(AbnCheck.Fault fault) implements NewPracticeResult {}

  /** Nothing was created. The form can be sent again with the IDs of all of these. */
  record AbnInUse(List<Practice> practices) implements NewPracticeResult {}

  /** This form created a practice with other details, so nothing was created now. */
  record FormUsed(Practice practice) implements NewPracticeResult {}
}
