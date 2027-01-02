package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.transfers.requests.SigningPack.State;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;

/**
 * Records that Staff checked who a Patient is (D-13). It counts for every Request of the
 * SigningPack, and can come before or after the signature. {@link MissingForSending} asks for it.
 */
@ApplicationScoped
public class PatientChecks {

  /** Far more than mistakes need. Each one stays in the History. */
  private static final int MOST_PER_DAY = 20;

  private static final Duration DAY = Duration.ofDays(1);

  private final Transactions transactions;
  private final History history;
  private final Clock clock;

  public PatientChecks(Transactions transactions, History history, Clock clock) {
    this.transactions = transactions;
    this.history = history;
    this.clock = clock;
  }

  /**
   * For the first time, or in the place of another one. Once something was sent, only when none
   * counts any more.
   *
   * @param packVersion of what the page showed about the Patient, because that was compared
   * @param version of the check that the page showed, or 0 for none
   * @param kind or null when nobody chose one
   * @param isKnown whether the practice knew the Patient before. Only counts for {@link
   *     PatientCheckKind#MATCHED}. Null when nobody said it
   */
  public PatientCheckResult record(
      PracticeScope scope,
      SignedIn who,
      UUID pack,
      int packVersion,
      int version,
      PatientCheckKind kind,
      Boolean isKnown) {
    var wrong = wrong(kind, isKnown);
    return LimitedTime.run(
        transactions,
        scope,
        "A check of a Patient",
        connection -> {
          var found = hold(connection, who, pack);
          if (found == null) {
            return new PatientCheckResult.NotFound();
          }
          var before = found.patientCheck();
          var counting = found.isPatientChecked() ? before : null;
          var isSamePack = packVersion == found.version();
          // Again, because the answer was lost. With the version that counts now it is another one,
          // even if it was done in the same way.
          if (wrong == null
              && isSamePack
              && counting != null
              && counting.version() == version + 1
              && counting.kind() == kind
              && counting.by().equals(who.person())) {
            return new PatientCheckResult.Done(counting);
          }
          var refusal = refusalOf(found);
          if (refusal != null) {
            return refusal;
          }
          if (!isSamePack) {
            return new PatientCheckResult.DetailsChanged();
          }
          if (version != versionOf(before)) {
            return new PatientCheckResult.ChangedMeanwhile();
          }
          if (wrong != null) {
            return new PatientCheckResult.Wrong(wrong);
          }
          var event =
              counting == null || counting.kind() == kind
                  ? HistoryEvent.PRIVATE_PERSON_CHECKED
                  : HistoryEvent.PRIVATE_PERSON_CHECK_CHANGED;
          var now = clock.instant();
          var earlier =
              History.nthLast(
                  connection,
                  pack,
                  Set.of(
                      HistoryEvent.PRIVATE_PERSON_CHECKED,
                      HistoryEvent.PRIVATE_PERSON_CHECK_CHANGED),
                  MOST_PER_DAY);
          if (earlier.isPresent() && now.isBefore(earlier.get().plus(DAY))) {
            return new PatientCheckResult.Limit(earlier.get().plus(DAY));
          }
          PatientCheckRows.save(connection, pack, kind, who.person(), now);
          history.record(
              connection,
              event,
              Actor.person(who.person()),
              pack,
              Detail.changed(
                  Detail.Name.PRIVATE_PERSON_CHECK,
                  counting == null ? null : counting.kind(),
                  kind));
          return done(connection, pack);
        });
  }

  private static WrongPatientCheck wrong(PatientCheckKind kind, Boolean isKnown) {
    if (kind == null) {
      return WrongPatientCheck.KIND_MISSING;
    }
    if (kind != PatientCheckKind.MATCHED) {
      return null;
    }
    if (isKnown == null) {
      return WrongPatientCheck.KNOWN_MISSING;
    }
    return isKnown ? null : WrongPatientCheck.NOT_KNOWN;
  }

  /**
   * Because it was a mistake. It can be recorded again.
   *
   * @param version of the check that the page showed
   */
  public PatientCheckResult withdraw(PracticeScope scope, SignedIn who, UUID pack, int version) {
    return LimitedTime.run(
        transactions,
        scope,
        "The withdrawal of a check of a Patient",
        connection -> {
          var found = hold(connection, who, pack);
          if (found == null) {
            return new PatientCheckResult.NotFound();
          }
          var before = found.patientCheck();
          // Again, because the answer was lost, or a colleague did the same.
          if (before != null
              && before.state() == PatientCheckState.WITHDRAWN
              && before.version() == version + 1) {
            return new PatientCheckResult.Done(before);
          }
          var refusal = refusalOf(found);
          if (refusal != null) {
            return refusal;
          }
          if (!found.isPatientChecked() || version != before.version()) {
            return new PatientCheckResult.ChangedMeanwhile();
          }
          end(
              connection,
              found,
              PatientCheckState.WITHDRAWN,
              history,
              Actor.person(who.person()),
              HistoryEvent.PRIVATE_PERSON_CHECK_WITHDRAWN);
          return done(connection, pack);
        });
  }

  /**
   * In the transaction of whatever ended it, while the pack is held. One that doesn't count stays
   * as it is. Whatever was compared before says nothing about another name or date of birth (G-14),
   * and nothing when somebody doesn't believe it.
   *
   * @param before as it was until then
   * @param why {@link PatientCheckState#DETAILS_CHANGED} or {@link PatientCheckState#NOT_BELIEVED}
   */
  static void endBecause(
      Connection connection,
      History history,
      Actor actor,
      SigningPack before,
      PatientCheckState why)
      throws SQLException {
    if (before.isPatientChecked()) {
      end(
          connection,
          before,
          why,
          history,
          actor,
          why == PatientCheckState.NOT_BELIEVED
              ? HistoryEvent.PRIVATE_PERSON_NOT_BELIEVED
              : HistoryEvent.PRIVATE_PERSON_CHECK_ENDED);
    }
  }

  private static void end(
      Connection connection,
      SigningPack pack,
      PatientCheckState why,
      History history,
      Actor actor,
      HistoryEvent event)
      throws SQLException {
    PatientCheckRows.end(connection, pack.id(), why);
    history.record(
        connection,
        event,
        actor,
        pack.id(),
        Detail.changed(Detail.Name.PRIVATE_PERSON_CHECK, pack.patientCheck().kind(), null));
  }

  /** The practice, then the pack. Null when there is none. */
  private SigningPack hold(Connection connection, SignedIn who, UUID pack) throws SQLException {
    PracticeLock.hold(connection, clock, who, Action.CHECK_PRIVATE_PERSON);
    PackRows.hold(connection, pack);
    return PackRows.read(connection, pack).orElse(null);
  }

  private static PatientCheckResult refusalOf(SigningPack pack) {
    if (pack.state() == State.ENDED && !pack.canCheckPatient()) {
      return new PatientCheckResult.Ended();
    }
    return pack.canCheckPatient() ? null : new PatientCheckResult.Sent();
  }

  private static int versionOf(PatientCheck check) {
    return check == null ? 0 : check.version();
  }

  private static PatientCheckResult done(Connection connection, UUID pack) throws SQLException {
    return new PatientCheckResult.Done(PatientCheckRows.of(connection, pack).orElseThrow());
  }
}
