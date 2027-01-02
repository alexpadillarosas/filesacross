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
 * One person signed the whole SigningPack on a screen, so it counts for all of its Requests. A form
 * on paper has its own, for its Request alone.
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
   * For the form on a screen, for the first time, or corrected, as long as nothing was sent.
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
          if (found == null || found.signedForm() == null) {
            return new SignerCheckResult.NotFound();
          }
          return record(
              connection,
              new Form(
                  pack,
                  new SignedWith.Screen(found.signedForm()),
                  found.state() == State.ENDED,
                  found.canCheckSigner()),
              who,
              version,
              seen);
        });
  }

  /** The same for the form that somebody signed on paper for one Request. */
  public SignerCheckResult recordForPaper(
      PracticeScope scope, SignedIn who, UUID request, int version, String typed) {
    var seen = TypedName.clean(typed);
    return LimitedTime.run(
        transactions,
        scope,
        "A check of a signer on paper",
        connection -> {
          PracticeLock.hold(connection, clock, who, Action.CHECK_SIGNER);
          var pack = RequestRows.packOf(connection, request).orElse(null);
          if (pack == null) {
            return new SignerCheckResult.NotFound();
          }
          PackRows.hold(connection, pack);
          var found = PackRows.read(connection, pack).orElseThrow();
          var one = found.request(request);
          if (one.paper() == null) {
            return new SignerCheckResult.NotFound();
          }
          return record(
              connection,
              new Form(
                  request,
                  new SignedWith.Paper(one.paper()),
                  one.isFinished(),
                  found.canCheckSigner(one)),
              who,
              version,
              seen);
        });
  }

  /**
   * @param subject the SigningPack, or the Request of a form on paper
   * @param isEnded whether nothing waits for a check any more
   */
  private record Form(UUID subject, SignedWith with, boolean isEnded, boolean canCheck) {}

  private SignerCheckResult record(
      Connection connection, Form form, SignedIn who, int version, String seen)
      throws SQLException {
    if (form.with().signer() == null) {
      return new SignerCheckResult.NotFound();
    }
    var before = form.with().check();
    // Again, because the answer was lost.
    if (before != null && before.seen().equals(seen) && before.by().equals(who.person())) {
      return new SignerCheckResult.Done(before);
    }
    if (form.isEnded()) {
      return new SignerCheckResult.Ended();
    }
    if (!form.canCheck()) {
      return new SignerCheckResult.Sent();
    }
    if (version != (before == null ? 0 : before.version())) {
      return new SignerCheckResult.ChangedMeanwhile();
    }
    var wrong = wrong(seen);
    return wrong == null
        ? save(connection, who.person(), form, seen, before == null)
        : new SignerCheckResult.Wrong(wrong);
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
      Connection connection, UUID person, Form form, String seen, boolean isFirst)
      throws SQLException {
    var subject = form.subject();
    var isOnPaper = form.with() instanceof SignedWith.Paper;
    if (isOnPaper) {
      PaperFormRows.saveCheck(connection, subject, seen, person, clock.instant());
    } else {
      SignerRows.saveCheck(connection, subject, seen, person, clock.instant());
    }
    history.record(
        connection,
        isFirst ? HistoryEvent.SIGNER_CHECKED : HistoryEvent.SIGNER_CHECK_CORRECTED,
        Actor.person(person),
        subject);
    var saved =
        isOnPaper
            ? PaperFormRows.check(connection, subject)
            : SignerRows.check(connection, subject);
    return new SignerCheckResult.Done(saved.orElseThrow());
  }
}
