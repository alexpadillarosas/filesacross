package com.filesacross.core.checks;

import com.filesacross.core.details.PracticeOverview;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.gate.PracticeCheck;
import com.filesacross.core.identity.CheckState;
import com.filesacross.core.names.Alphabets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Everything that the Super Admin needs to check one practice.
 *
 * @param checks those that count for the details as they are now
 * @param practiceAdmins everybody who can be confirmed on the phone
 * @param emailState of the email that said that checked details changed, or null without one
 */
public record ChecksOverview(
    PracticeOverview practice,
    List<Check> checks,
    List<PracticeAdmin> practiceAdmins,
    EmailState emailState) {

  /**
   * @param by the name of the Super Admin
   * @param timesRecorded to be named by whoever corrects it
   * @param registerName null, except for the ABN
   * @param listing null, except for the listing
   * @param practiceAdmin null, except for the call: who was confirmed, as they were then
   */
  public record Check(
      PracticeCheck kind,
      String by,
      Instant at,
      int timesRecorded,
      String registerName,
      String listing,
      PracticeAdmin practiceAdmin) {}

  /**
   * @param name null for somebody who never gave one
   */
  public record PracticeAdmin(UUID id, String name, String email) {}

  /** Letters of two alphabets can look the same, so that one name can be mistaken for another. */
  public boolean nameMixesAlphabets() {
    return Alphabets.areMixedIn(practice.details().name());
  }

  public CheckState state() {
    return CheckState.of(practice.missing().isEmpty(), checks.size());
  }
}
