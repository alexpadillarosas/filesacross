package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.transfers.requests.SigningPack.State;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.UUID;

/**
 * Records that Staff checked who signed for a Patient, and why that person may, and what they saw.
 * One person signed the whole SigningPack, so it counts for all of its Requests.
 */
@ApplicationScoped
public class SignerChecks {

  /** The same as in the database. */
  private static final int LONGEST = 500;

  private final Transactions transactions;
  private final History history;
  private final Clock clock;

  public SignerChecks(Transactions transactions, History history, Clock clock) {
    this.transactions = transactions;
    this.history = history;
    this.clock = clock;
  }

  /**
   * For the first time, or corrected, as long as nothing was sent.
   *
   * @param version of the check that the page showed, or 0 for none
   * @param typed what was seen, in words. When it is refused, it is written nowhere
   */
  public SignerCheckResult record(
      PracticeScope scope, SignedIn who, UUID pack, int version, String typed) {
    var seen = TypedName.clean(typed);
    return LimitedTime.run(
        transactions,
        scope,
        "A check of a signer",
        connection -> {
          PracticeLock.hold(connection, clock, who, Action.CHECK_SIGNER);
          PackRows.hold(connection, pack);
          var found = PackRows.read(connection, pack).orElse(null);
          if (found == null || found.signer() == null) {
            return new SignerCheckResult.NotFound();
          }
          var before = found.signedForm().check();
          // Again, because the answer was lost.
          if (before != null && before.seen().equals(seen) && before.by().equals(who.person())) {
            return new SignerCheckResult.Done(before);
          }
          if (found.state() == State.ENDED && !found.canCheckSigner()) {
            return new SignerCheckResult.Ended();
          }
          if (!found.canCheckSigner()) {
            return new SignerCheckResult.Sent();
          }
          if (version != (before == null ? 0 : before.version())) {
            return new SignerCheckResult.ChangedMeanwhile();
          }
          var wrong = wrong(seen);
          return wrong == null
              ? save(connection, who.person(), pack, seen, before == null)
              : new SignerCheckResult.Wrong(wrong);
        });
  }

  private static WrongSignerCheck wrong(String seen) {
    if (TypedName.isMissing(seen)) {
      return WrongSignerCheck.MISSING;
    }
    if (seen.codePointCount(0, seen.length()) > LONGEST) {
      return WrongSignerCheck.TOO_LONG;
    }
    return DocumentNumber.isIn(seen) ? WrongSignerCheck.LOOKS_LIKE_NUMBER : null;
  }

  private SignerCheckResult save(
      Connection connection, UUID person, UUID pack, String seen, boolean isFirst)
      throws SQLException {
    SignerRows.saveCheck(connection, pack, seen, person, clock.instant());
    history.record(
        connection,
        isFirst ? HistoryEvent.SIGNER_CHECKED : HistoryEvent.SIGNER_CHECK_CORRECTED,
        Actor.person(person),
        pack);
    return new SignerCheckResult.Done(SignerRows.check(connection, pack).orElseThrow());
  }
}
