package com.filesacross.transfers.requests;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.access.Grants;
import com.filesacross.core.access.Grants.EndReason;
import com.filesacross.core.access.Grants.Held;
import com.filesacross.core.access.Grants.TimeLeft;
import com.filesacross.core.access.Grants.Visit;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.files.FilePurpose;
import com.filesacross.core.files.FileVault;
import com.filesacross.core.files.FileVault.NewFile;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.GrantPurpose;
import com.filesacross.core.gate.RefusedException;
import com.filesacross.core.gate.SigningDevice;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.transfers.requests.SigningPack.State;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

/**
 * The form of a SigningPack on the practice's tablet or the Patient's own phone: Staff show a code,
 * the device opens the form with it once, and the Patient, or whoever signs for the Patient, reads
 * it after giving the date of birth, and signs it. Which device it is, only the grant says, as
 * Staff chose it. A link that was emailed opens the same form in another way: see {@link
 * EmailedForms}. The first signature ends every way to sign it. Whoever holds more than one thing
 * takes the practice first, then the pack, its Requests, the grant, and its session.
 */
@ApplicationScoped
public class SigningForms {

  private final Transactions transactions;
  private final Grants grants;
  private final Gate gate;
  private final History history;
  private final FileVault files;
  private final RequestLifecycle lifecycle;
  private final Outbox outbox;
  private final FormWords words;
  private final Clock clock;

  public SigningForms(
      Transactions transactions,
      Grants grants,
      Gate gate,
      History history,
      FileVault files,
      RequestLifecycle lifecycle,
      Outbox outbox,
      FormWords words,
      Clock clock) {
    this.transactions = transactions;
    this.grants = grants;
    this.gate = gate;
    this.history = history;
    this.files = files;
    this.lifecycle = lifecycle;
    this.outbox = outbox;
    this.words = words;
    this.clock = clock;
  }

  /**
   * A new code for this device. The last one, and the form that it opened, stop at once, also on
   * the other device.
   */
  public CodeResult showCode(PracticeScope scope, SignedIn who, UUID pack, SigningDevice device) {
    var purpose = GrantPurpose.signingOn(device);
    return run(
        scope,
        connection -> {
          if (PackRows.read(connection, pack).isEmpty()) {
            return new CodeResult.NotFound();
          }
          PracticeLock.hold(connection, clock, who, Action.SHOW_SIGNING_CODE);
          var refusal = refusalOf(held(connection, pack));
          if (refusal.isPresent()) {
            return refusal.get();
          }
          var wait = grants.waitUntil(connection, purpose, pack);
          if (wait.isPresent()) {
            return new CodeResult.Limit(wait.get());
          }
          PackRows.saveCorrection(connection, pack, null);
          return new CodeResult.Shown(grants.make(connection, purpose, pack, who.person()));
        });
  }

  /**
   * Why nobody can be given a way to sign it now, neither a code nor a link. Nothing when somebody
   * can.
   *
   * @param held the pack, or nothing when it was deleted meanwhile
   */
  static Optional<CodeResult> refusalOf(Optional<SigningPack> held) {
    if (held.isEmpty()) {
      return Optional.of(new CodeResult.NotFound());
    }
    var pack = held.get();
    if (pack.state() == State.ENDED) {
      return Optional.of(new CodeResult.Ended());
    }
    // Some of it can be signed on paper, and then the others still wait.
    if (!pack.isWaiting()) {
      return Optional.of(new CodeResult.Signed());
    }
    return pack.rejected()
        .<CodeResult>map(CodeResult.Rejected::new)
        .or(() -> pack.twice().map(two -> new CodeResult.SameTwice(two.merged(), two.other())));
  }

  /**
   * How far the form got. It says nothing about the Patient, not even where the form was emailed
   * to, so nobody is recorded for it.
   */
  public Optional<FormProgress> progress(PracticeScope scope, SignedIn who, UUID pack) {
    return run(
        scope,
        connection -> {
          var current = PackRows.read(connection, pack);
          if (current.isEmpty()) {
            return Optional.empty();
          }
          var hasEnded = current.get().state() == State.ENDED;
          var newest = grants.newest(connection, pack);
          var correction = PackRows.correction(connection, pack);
          var canBeSigned = current.get().canBeSigned();
          var emailed =
              FormEmailRows.newest(connection, pack, canBeSigned, clock.instant()).orElse(null);
          PracticeLock.check(connection, clock, who, Action.SEE_REQUEST);
          return Optional.of(
              newest
                  .map(one -> FormProgress.of(one, correction, hasEnded, emailed))
                  .orElseGet(() ->
                      new FormProgress(
                          null, null, FormProgress.Stage.NOT_OPEN, null, correction, emailed)));
        });
  }

  /**
   * @param session the token that the browser gets, and that nobody sees again
   * @param form names this opening of the form from now on. When the same form is opened again, it
   *     is another one
   * @param device that Staff showed the code for
   */
  public record Opened(String session, UUID form, SigningDevice device, TimeLeft time) {

    private static Opened of(String session, Held held, TimeLeft time) {
      return new Opened(session, held.opening(), deviceOf(held), time);
    }
  }

  private static SigningDevice deviceOf(Held held) {
    return held.caller().purpose().device();
  }

  /**
   * Opens the form with its code, which is used up then. Nothing for every code that doesn't work,
   * whatever the reason, also when the practice or the Request can't go on. Then it isn't used up.
   *
   * @param earlier the token of the session that the browser has, or null. Whoever scans another
   *     code wants to be rid of the form before, so it ends in any case. With the same code it
   *     stays, but the date of birth is asked for again
   */
  public Optional<Opened> open(String code, String earlier) {
    var again = openAgain(code, earlier);
    if (again.isPresent()) {
      return again;
    }
    grants.leave(earlier, null, EndReason.OTHER_CODE);
    return grants
        .scopeOfCode(code)
        .flatMap(scope ->
            run(
                scope,
                connection -> {
                  var found = grants.unopened(connection, code);
                  if (found.isEmpty()) {
                    return Optional.empty();
                  }
                  PracticeLock.hold(connection);
                  var grant = found.get();
                  var visitor =
                      new Caller.GrantHolder(
                          grant.grant(),
                          grant.purpose(),
                          PracticeStates.current(connection),
                          false);
                  if (gate.decide(visitor, Action.GO_ON_SIGNING) != Decision.ALLOWED
                      || !isWaiting(held(connection, grant.subject()))) {
                    return Optional.empty();
                  }
                  var session = grants.open(connection, grant);
                  if (session.isEmpty()) {
                    return Optional.empty();
                  }
                  var held = grants.held(connection, session.get()).orElseThrow();
                  return Optional.of(
                      Opened.of(session.get(), held, grants.timeLeft(connection, held)));
                }));
  }

  /** Nothing unless this browser has the form open that it opened with this code. */
  private Optional<Opened> openAgain(String code, String session) {
    return grants
        .find(session)
        .flatMap(visit ->
            run(
                visit.scope(),
                connection -> {
                  PracticeLock.hold(connection);
                  var pack = held(connection, visit.subject());
                  var held = grants.held(connection, session);
                  if (held.isEmpty()
                      || !isWaiting(pack)
                      || gate.decide(held.get().caller(), Action.GO_ON_SIGNING) != Decision.ALLOWED
                      || !grants.askAgain(connection, held.get(), code)) {
                    return Optional.empty();
                  }
                  var now = grants.stay(connection, held.get(), session);
                  return now.isEmpty()
                      ? Optional.empty()
                      : Optional.of(
                          Opened.of(session, now.get(), grants.timeLeft(connection, now.get())));
                }));
  }

  /**
   * For a browser that shows no form any more. Nothing happens when it has none open.
   *
   * @param form that is meant, so that an old page never closes a newer one. Null for whatever is
   *     open
   */
  public void leave(String session, UUID form) {
    grants.leave(session, form, EndReason.LEFT);
  }

  /**
   * What the form says now, and how much time is left.
   *
   * @param isActivity whether the visitor did something. The page also asks by itself
   */
  public FormAnswer look(Visit visit, String session, boolean isActivity) {
    return answer(
        visit,
        session,
        Action.GO_ON_SIGNING,
        false,
        (connection, held, current) -> {
          var now = isActivity ? grants.stay(connection, held, session) : Optional.of(held);
          return now.isEmpty() ? new FormAnswer.Closed() : shown(connection, now.get(), current);
        });
  }

  /**
   * The Patient's date of birth, in every way that Staff can type it too. A try is counted before
   * it is compared, and stays so, also when comparing it takes too long (see {@link
   * Grants#countTry}).
   */
  public FormAnswer giveDateOfBirth(Visit visit, String session, String typed) {
    var date = TypedDate.of(typed);
    var isLast = new boolean[1];
    var counted =
        answer(
            visit,
            session,
            Action.GO_ON_SIGNING,
            false,
            (connection, held, current) -> {
              // Asked twice, because the answer to the right one was lost.
              if (held.isConfirmed()) {
                return shown(connection, held, current);
              }
              if (date.isEmpty()) {
                return new FormAnswer.NotADate();
              }
              var tried = grants.countTry(connection, held);
              if (tried.isEmpty()) {
                grants.end(connection, held, EndReason.WRONG_ANSWERS);
                return new FormAnswer.Locked();
              }
              isLast[0] = tried.get().isLast();
              return null;
            });
    if (counted != null) {
      return counted;
    }
    return answer(
        visit,
        session,
        Action.GO_ON_SIGNING,
        true,
        (connection, held, current) -> {
          var isRight = current.patient().dateOfBirth().equals(date.get());
          if (!isRight && !held.isConfirmed()) {
            if (isLast[0]) {
              grants.end(connection, held, EndReason.WRONG_ANSWERS);
              return new FormAnswer.Locked();
            }
            return grants.stay(connection, held, session).isPresent()
                ? new FormAnswer.WrongDate()
                : new FormAnswer.Closed();
          }
          var now = grants.stay(connection, held, session);
          if (now.isEmpty()) {
            return new FormAnswer.Closed();
          }
          var known = isRight ? grants.confirm(connection, now.get()) : now.get();
          return shown(connection, known, current);
        });
  }

  /**
   * The form with whoever helps the Patient or signs for the Patient. Nothing of that is stored
   * before somebody signs, so the same is sent again with the signature.
   */
  public FormAnswer sayWho(Visit visit, String session, WhoSigns.Typed typed) {
    return answer(
        visit,
        session,
        Action.SEE_WHAT_IS_SIGNED,
        false,
        (connection, held, current) -> {
          var now = grants.stay(connection, held, session);
          if (now.isEmpty()) {
            return new FormAnswer.Closed();
          }
          if (isForSomeoneElse(typed) != current.patient().someoneElseSigns()) {
            return new FormAnswer.ChangedMeanwhile();
          }
          var checked = WhoSigns.check(connection, typed);
          return checked.wrong().isEmpty()
              ? shown(connection, now.get(), current, checked.who())
              : new FormAnswer.WrongDetails(checked.wrong());
        });
  }

  private static boolean isForSomeoneElse(WhoSigns.Typed typed) {
    return typed.signer() != null;
  }

  /**
   * Closes the form unsigned, because something in it is wrong. Nobody else signs it either, with a
   * code or a link, until Staff show or email it again.
   *
   * @param version that the visitor saw
   */
  public FormAnswer giveBack(Visit visit, String session, int version, FormProblem problem) {
    return answer(
        visit,
        session,
        Action.RETURN_UNSIGNED,
        true,
        (connection, held, current) -> {
          // What was wrong can be right by now.
          if (current.version() != version) {
            return new FormAnswer.ChangedMeanwhile();
          }
          if (!grants.endReturned(connection, held)) {
            return new FormAnswer.Closed();
          }
          outbox.removeWaiting(connection, Outbox.Subject.formToSign(visit.subject()));
          PackRows.saveCorrection(connection, visit.subject(), problem);
          history.record(
              connection,
              HistoryEvent.SIGNING_RETURNED,
              Actor.VISITOR,
              visit.subject(),
              Detail.of(Detail.Name.DEVICE, deviceOf(held)),
              Detail.of(Detail.Name.REASON, problem));
          return new FormAnswer.Returned();
        });
  }

  /**
   * What is stored outside of any transaction.
   *
   * @param at the moment of the signature, as the file says it
   */
  private record Prepared(NewFile file, Instant at) {}

  /**
   * Signs the form. The file is stored first, and outside of any transaction, because the store can
   * be slow. Only then one transaction checks everything again, and says that it is the Signed
   * Form, together with everything that follows from it. When that doesn't happen, whatever the
   * reason, nobody signed anything, and the clean-up removes the file.
   *
   * @throws com.filesacross.core.TemporarilyUnavailableException when it couldn't be stored. Then
   *     nothing was signed, and it can be tried again
   */
  public FormAnswer sign(Visit visit, String session, GivenSignature given) {
    var prepared = new Prepared[1];
    var refused =
        answer(
            visit,
            session,
            Action.SIGN,
            true,
            (connection, held, current) -> {
              var ready = compare(connection, current, given);
              if (ready.refusal() != null) {
                return ready.refusal();
              }
              if (grants.stay(connection, held, session).isEmpty()) {
                return new FormAnswer.Closed();
              }
              var now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
              var pack = visit.subject();
              var content =
                  SignedFormFile.of(
                      ready.text(),
                      ready.who(),
                      given,
                      deviceOf(held),
                      pack,
                      now,
                      TimeZones.zone(connection));
              var file = files.begin(connection, FilePurpose.SIGNED_FORM, pack, content);
              if (file.isEmpty()) {
                return new FormAnswer.TooManyTries();
              }
              prepared[0] = new Prepared(file.get(), now);
              return null;
            });
    if (refused != null) {
      return refused;
    }
    files.store(prepared[0].file());
    return answer(
        visit,
        session,
        Action.SIGN,
        true,
        (connection, held, current) -> {
          var ready = compare(connection, current, given);
          return ready.refusal() == null
              ? finish(connection, held, prepared[0], ready, given.method())
              : ready.refusal();
        });
  }

  /** The practice and the pack are held. Then come the Requests, the grant, and the file. */
  private FormAnswer finish(
      Connection connection, Held held, Prepared prepared, Ready ready, SigningMethod method)
      throws SQLException {
    var pack = held.subject();
    var waiting = lifecycle.holdWaiting(connection, pack);
    if (!grants.endSigned(connection, held)) {
      return new FormAnswer.Closed();
    }
    if (!files.keep(connection, prepared.file())) {
      // Everything is undone.
      throw new TemporarilyUnavailableException("A signed form came too late to be kept");
    }
    var device = deviceOf(held);
    var who = ready.who();
    SignedFormRows.add(
        connection,
        pack,
        prepared.file().id(),
        method,
        device,
        ready.text().words(),
        prepared.at(),
        who instanceof WhoSigns.Patient(var helper) ? helper : null);
    if (who instanceof WhoSigns.SomeoneElse signer) {
      SignerRows.add(connection, pack, signer);
    }
    history.record(
        connection,
        HistoryEvent.SIGNING_FINISHED,
        Actor.VISITOR,
        pack,
        Detail.of(Detail.Name.DEVICE, device),
        Detail.of(Detail.Name.METHOD, method),
        Detail.of(Detail.Name.SIGNER, who.kind()));
    lifecycle.sign(connection, Actor.VISITOR, pack, waiting, prepared.at());
    return new FormAnswer.Signed();
  }

  /**
   * @param refusal why it can't be signed like this, or null. Then the other two are there
   */
  private record Ready(WhoSigns who, FormText text, FormAnswer refusal) {

    private static Ready not(FormAnswer refusal) {
      return new Ready(null, null, refusal);
    }
  }

  /** Makes the text anew, with everything as it is now, and compares it with what was read. */
  private Ready compare(Connection connection, SigningPack pack, GivenSignature given)
      throws SQLException {
    var typed = given.who();
    if (isForSomeoneElse(typed) != pack.patient().someoneElseSigns()) {
      return Ready.not(new FormAnswer.ChangedMeanwhile());
    }
    // Whatever is wrong with it was never on a screen.
    var who = WhoSigns.check(connection, typed).who();
    var text = who == null ? null : textOf(connection, pack, who);
    if (text == null || !text.fingerprint().equals(given.fingerprint())) {
      return Ready.not(new FormAnswer.ChangedMeanwhile());
    }
    var signer = who instanceof WhoSigns.SomeoneElse other ? other.name() : pack.patient().name();
    var wrong = given.wrong(name -> PackRows.isSameName(connection, name, signer));
    return wrong.isEmpty()
        ? new Ready(who, text, null)
        : Ready.not(new FormAnswer.NotSignedYet(wrong));
  }

  /**
   * Whether this browser signed the form that it had open, for one whose answer was lost. Only yes
   * is sure. No can also mean that this isn't known here any more (see {@link Grants#wasSigned}).
   */
  public boolean wasSigned(String session, UUID form) {
    return grants.wasSigned(session, form);
  }

  /** Something for a visitor whose session is still there, and who may do it. */
  @FunctionalInterface
  private interface Work {
    FormAnswer with(Connection connection, Held held, SigningPack current) throws SQLException;
  }

  /**
   * @param isChange whether nobody else may change the practice or the pack meanwhile
   */
  private FormAnswer answer(
      Visit visit, String session, Action action, boolean isChange, Work work) {
    var pack = visit.subject();
    return run(
        visit.scope(),
        connection -> {
          if (isChange) {
            PracticeLock.hold(connection);
            PackRows.hold(connection, pack);
          }
          // Before the session. When Staff correct the date of birth between the two, whoever gave
          // the old date would otherwise be shown the new details.
          var current = PackRows.read(connection, pack);
          var held = grants.held(connection, session);
          if (held.isEmpty() || current.isEmpty()) {
            return new FormAnswer.Closed();
          }
          var decision = gate.decide(held.get().caller(), action);
          if (decision != Decision.ALLOWED) {
            throw new RefusedException(decision);
          }
          if (!current.get().canBeSigned()) {
            grants.stop(connection, held.get());
            return new FormAnswer.Closed();
          }
          return work.with(connection, held.get(), current.get());
        });
  }

  /** Nothing when it was deleted meanwhile. */
  static Optional<SigningPack> held(Connection connection, UUID pack) throws SQLException {
    PackRows.hold(connection, pack);
    return PackRows.read(connection, pack);
  }

  static boolean isWaiting(Optional<SigningPack> pack) {
    return pack.isPresent() && pack.get().canBeSigned();
  }

  /** Whoever signs for the Patient hasn't said yet who that is. */
  FormAnswer.Open shown(Connection connection, Held held, SigningPack pack) throws SQLException {
    return shown(connection, held, pack, pack.patient().someoneElseSigns() ? null : WhoSigns.ALONE);
  }

  /**
   * Nothing about the Patient or the practice until the date of birth was right.
   *
   * @param who signs, or null when nobody has said that yet
   */
  private FormAnswer.Open shown(Connection connection, Held held, SigningPack pack, WhoSigns who)
      throws SQLException {
    var time = grants.timeLeft(connection, held);
    if (gate.decide(held.caller(), Action.SEE_WHAT_IS_SIGNED) != Decision.ALLOWED) {
      return new FormAnswer.Open(time, null);
    }
    var basis = textOf(connection, pack, WhoSigns.ALONE);
    return new FormAnswer.Open(
        time,
        new ShownForm(
            pack.version(),
            basis.fingerprint(),
            basis.name(),
            basis.born(),
            pack.patient().someoneElseSigns(),
            who == null ? null : textOf(connection, pack, who)));
  }

  private FormText textOf(Connection connection, SigningPack pack, WhoSigns who)
      throws SQLException {
    // The gate lets nobody in here before a practice was checked.
    var practice = Identities.standing(connection).lastChecked().identity();
    var patient = pack.patient();
    var today = TimeZones.today(connection, clock.instant());
    return words.with(
        new FormFacts(
            patient,
            practice.name(),
            practice.phone(),
            // The ones that the signature is for, and none that was signed on paper.
            pack.stillAsked().stream().map(NamedPractice::of).toList(),
            who,
            Age.isUnder18(patient.dateOfBirth(), today)));
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, "A form to sign", work);
  }
}
