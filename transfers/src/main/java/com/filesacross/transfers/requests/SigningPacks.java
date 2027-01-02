package com.filesacross.transfers.requests;

import com.filesacross.core.access.Grants;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.transfers.directory.Addresses;
import com.filesacross.transfers.directory.Directory;
import com.filesacross.transfers.requests.SigningPack.State;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Prepares what a Patient signs once, for one or more Old Practices (AD-15), and changes it. The
 * gate has already said that this is allowed.
 */
@ApplicationScoped
public class SigningPacks {

  /** What the form says. Another one is another form, which must be emailed again. */
  private static final Set<PackPart> ON_THE_FORM =
      EnumSet.of(
          PackPart.NAME,
          PackPart.PREVIOUS_NAME,
          PackPart.DATE_OF_BIRTH,
          PackPart.SOMEONE_ELSE_SIGNS,
          PackPart.OLD_PRACTICES);

  private final Transactions transactions;
  private final RequestLifecycle lifecycle;
  private final Grants grants;
  private final Outbox outbox;
  private final History history;
  private final Clock clock;

  public SigningPacks(
      Transactions transactions,
      RequestLifecycle lifecycle,
      Grants grants,
      Outbox outbox,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.lifecycle = lifecycle;
    this.grants = grants;
    this.outbox = outbox;
    this.history = history;
    this.clock = clock;
  }

  /**
   * One pack, with one Request for each Old Practice, all waiting for the signature.
   *
   * @param form the same each time that this form is sent
   * @param chosen the Old Practices, by their entries in the Directory
   * @param shown the open Requests for the same Patient that the person has seen
   */
  public PackResult prepare(
      PracticeScope scope,
      SignedIn who,
      UUID form,
      PatientDetails.Typed typed,
      List<UUID> chosen,
      Set<UUID> shown) {
    return run(
        scope,
        connection -> {
          var most = SettingValues.count(connection, Setting.RECIPIENTS_PER_FORM);
          var checked =
              PatientDetails.check(connection, typed, chosen, today(connection), most, null);
          if (!checked.wrong().isEmpty()) {
            return new PackResult.Wrong(checked.wrong(), most);
          }
          if (hasUnknown(connection, chosen)) {
            return new PackResult.NoSuchOldPractice();
          }
          var patient = checked.patient();
          PracticeLock.hold(connection, clock, who, Action.PREPARE_REQUEST);
          var earlier = PackRows.ofForm(connection, form);
          if (earlier.isPresent()) {
            var pack = PackRows.read(connection, earlier.get()).orElseThrow();
            return pack.says(
                    patient,
                    checked.appointment(),
                    chosen,
                    Directory.standingOf(connection, chosen))
                ? done(connection, pack)
                : new PackResult.FormUsed(PackRows.allOf(connection, pack.id()));
          }
          var refused = refusalOfNew(connection, patient, chosen, chosen.size(), null, shown);
          if (refused.isPresent()) {
            return refused.get();
          }
          Addresses.holdAll(connection, chosen);
          var decided = refusalOfDecided(connection, chosen);
          if (decided.isPresent()) {
            return decided.get();
          }
          var now = clock.instant();
          var id = Ids.next(now);
          PackRows.add(connection, id, patient, checked.appointment(), form, who.person(), now);
          var actor = Actor.person(who.person());
          history.record(connection, HistoryEvent.SIGNING_PACK_PREPARED, actor, id);
          lifecycle.start(connection, actor, id, chosen, Status.WAITING_FOR_SIGNATURE);
          return done(connection, PackRows.read(connection, id).orElseThrow());
        });
  }

  /**
   * Saves everything that a pack says, until it is signed. An Old Practice that isn't chosen any
   * more has its Request closed, and one that is new gets one. A Request that has ended stays as it
   * is, whether the form names it or not.
   *
   * @param version as the page showed it
   * @param named the Old Practices, by their entries in the Directory
   * @param page the one that shows the form
   */
  public PackResult change(
      PracticeScope scope,
      SignedIn who,
      UUID id,
      int version,
      PatientDetails.Typed typed,
      List<UUID> named,
      Set<UUID> shown,
      UUID page) {
    return run(
        scope,
        connection -> {
          if (PackRows.read(connection, id).isEmpty()) {
            return new PackResult.NotFound();
          }
          var held = hold(connection, who, id, named);
          if (held.isEmpty()) {
            return new PackResult.NotFound();
          }
          var before = held.get();
          // A lower limit since then doesn't keep anybody from correcting the rest.
          var most =
              Math.max(
                  SettingValues.count(connection, Setting.RECIPIENTS_PER_FORM),
                  before.chosen().size());
          var namedHere = before.asNamedHere(named);
          var chosen = before.withoutComplete(namedHere);
          // The same one twice is still said.
          var toCheck = new ArrayList<>(namedHere);
          toCheck.retainAll(chosen);
          var checked =
              PatientDetails.check(
                  connection, typed, toCheck, today(connection), most, before.appointment());
          var patient = checked.patient();
          // Saved already, by a try whose answer was lost or by somebody with the same idea.
          if (checked.wrong().isEmpty()
              && before.says(
                  patient,
                  checked.appointment(),
                  chosen,
                  Directory.standingOf(connection, chosen))) {
            return shownAgain(connection, who, before, page);
          }
          if (before.state() == State.SIGNED) {
            return new PackResult.Signed();
          }
          var refused = refusalOf(before, version);
          if (refused.isPresent()) {
            return refused.get();
          }
          if (!checked.wrong().isEmpty()) {
            return new PackResult.Wrong(checked.wrong(), most);
          }
          if (hasUnknown(connection, chosen)) {
            return new PackResult.NoSuchOldPractice();
          }
          var added = new ArrayList<>(chosen);
          added.removeAll(before.chosen());
          // Only the new ones: everything else about one that it named before can still be changed.
          var decided =
              refusalOfDecided(connection, added).or(() -> refusalOfSame(before, chosen, added));
          if (decided.isPresent()) {
            return decided.get();
          }
          var isAnotherName = !patient.name().equals(before.patient().name());
          var isAnotherBirth = !patient.dateOfBirth().equals(before.patient().dateOfBirth());
          // For somebody else, it is a new one, whatever it was before.
          if (!added.isEmpty() || isAnotherName && isAnotherBirth) {
            PracticeLock.check(connection, clock, who, Action.PREPARE_REQUEST);
          }
          // Whoever changes only the rest was warned before, or never had to be.
          var isComparedAgain =
              isAnotherName
                  || isAnotherBirth
                  || !Objects.equals(patient.previousName(), before.patient().previousName());
          var refusedNew =
              refusalOfNew(
                  connection, patient, isComparedAgain ? chosen : added, added.size(), id, shown);
          if (refusedNew.isPresent()) {
            return refusedNew.get();
          }
          PackRows.save(connection, id, patient, checked.appointment());
          var actor = Actor.person(who.person());
          var changed = changes(before, patient, checked.appointment(), chosen);
          recordChange(connection, actor, id, changed);
          if (changed.contains(PackPart.NAME) || changed.contains(PackPart.DATE_OF_BIRTH)) {
            PatientChecks.endBecause(
                connection, history, actor, before, PatientCheckState.DETAILS_CHANGED);
          }
          var correction = PackRows.correction(connection, id);
          if (correction != null && correction.isCorrectedBy(changed)) {
            PackRows.saveCorrection(connection, id, null);
          }
          if (changed.contains(PackPart.DATE_OF_BIRTH)) {
            // Whoever reads the form gave the other one, and this can be another Patient.
            Grants.askAgain(connection, id);
          }
          if (changed.stream().anyMatch(ON_THE_FORM::contains)) {
            grants.endEmailed(connection, id, Grants.EndReason.CHANGED, actor);
            outbox.removeWaiting(connection, Outbox.Subject.formToSign(id));
          }
          if (changed.contains(PackPart.EMAIL) || changed.contains(PackPart.SOMEONE_ELSE_SIGNS)) {
            FormEmailRows.outdate(connection, id);
          }
          // Before the others end, because a form that is open ends with the last one that waits.
          lifecycle.start(connection, actor, id, added, Status.WAITING_FOR_SIGNATURE);
          for (var request : before.requests()) {
            if (request.status() == Status.WAITING_FOR_SIGNATURE
                && !chosen.contains(request.oldPractice().id())) {
              lifecycle.change(
                  connection, actor, request.id(), Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
            }
          }
          return done(connection, PackRows.read(connection, id).orElseThrow());
        });
  }

  /**
   * Also after the signature, because no form says it.
   *
   * @param version as the page showed it
   * @param typed or null for none
   * @param page the one that shows the form
   */
  public PackResult changeAppointment(
      PracticeScope scope, SignedIn who, UUID id, int version, String typed, UUID page) {
    var appointment = TypedDate.of(typed).orElse(null);
    return run(
        scope,
        connection -> {
          if (PackRows.read(connection, id).isEmpty()) {
            return new PackResult.NotFound();
          }
          var held = hold(connection, who, id, List.of());
          if (held.isEmpty()) {
            return new PackResult.NotFound();
          }
          var before = held.get();
          var wrong =
              PatientDetails.appointmentProblem(
                  typed, appointment, today(connection), before.appointment());
          if (wrong.isEmpty() && Objects.equals(before.appointment(), appointment)) {
            return shownAgain(connection, who, before, page);
          }
          var refused = refusalOf(before, version);
          if (refused.isPresent()) {
            return refused.get();
          }
          if (wrong.isPresent()) {
            return new PackResult.Wrong(Set.of(wrong.get()), 0);
          }
          PackRows.save(connection, id, before.patient(), appointment);
          recordChange(
              connection, Actor.person(who.person()), id, EnumSet.of(PackPart.APPOINTMENT));
          return done(connection, PackRows.read(connection, id).orElseThrow());
        });
  }

  /**
   * The answer shows everything about the Patient, and no change says in the History who saw it. So
   * it counts as opening the form, unless the page did that before.
   */
  private PackResult shownAgain(Connection connection, SignedIn who, SigningPack pack, UUID page)
      throws SQLException {
    var requests = pack.requests().stream().map(SigningPack.Request::id).toList();
    var limit = OpeningRows.record(connection, clock, who, requests, page);
    return limit.isPresent() ? new PackResult.OpeningLimit(limit.get()) : done(connection, pack);
  }

  private PackResult done(Connection connection, SigningPack pack) throws SQLException {
    return new PackResult.Done(PackRows.withClosings(connection, pack, clock.instant()));
  }

  /**
   * The practice, the entries that the pack doesn't name yet, then the pack. Nobody can decide
   * about those entries until this is saved. Nothing when it was deleted meanwhile.
   *
   * @param named by the form
   */
  private Optional<SigningPack> hold(Connection connection, SignedIn who, UUID id, List<UUID> named)
      throws SQLException {
    PracticeLock.hold(connection, clock, who, Action.CHANGE_REQUEST);
    if (!named.isEmpty()) {
      // Whoever changes what the pack names holds the practice too, so it stays like this.
      var before = PackRows.read(connection, id);
      if (before.isEmpty()) {
        return before;
      }
      var added = new HashSet<>(before.get().asNamedHere(named));
      added.removeAll(before.get().chosen());
      Addresses.holdAll(connection, added);
    }
    PackRows.hold(connection, id);
    return PackRows.read(connection, id);
  }

  private static Optional<PackResult> refusalOf(SigningPack pack, int version) {
    if (pack.state() == State.ENDED) {
      return Optional.of(new PackResult.Ended());
    }
    return pack.version() == version
        ? Optional.empty()
        : Optional.of(new PackResult.ChangedMeanwhile());
  }

  /**
   * @param to the Old Practices for which an open Request would be the same
   * @param more how many Requests would be new
   */
  private Optional<PackResult> refusalOfNew(
      Connection connection,
      PatientDetails patient,
      Collection<UUID> to,
      int more,
      UUID except,
      Set<UUID> shown)
      throws SQLException {
    if (more > 0) {
      var limit = SettingValues.count(connection, Setting.NEW_REQUESTS_PER_DAY);
      var wait = PackRows.waitUntil(connection, clock.instant(), limit, more);
      if (wait.isPresent()) {
        return Optional.of(new PackResult.Limit(wait.get()));
      }
    }
    var existing = PackRows.existing(connection, patient, to, except);
    return existing.stream().allMatch(one -> shown.contains(one.id()))
        ? Optional.empty()
        : Optional.of(new PackResult.Exists(existing));
  }

  /**
   * Whether somebody chose an entry that can't be used any more. Nothing is replaced silently,
   * because the person chose another name.
   *
   * @param added those that the form names newly. They are held
   */
  private static Optional<PackResult> refusalOfDecided(
      Connection connection, Collection<UUID> added) throws SQLException {
    return Directory.whyNotChosen(connection, added)
        .map(one ->
            one.staying() == null
                ? new PackResult.Rejected(one.chosen())
                : new PackResult.Merged(one.chosen(), one.staying()));
  }

  /** Nobody adds the entry that stays beside the one that was merged with it. */
  private static Optional<PackResult> refusalOfSame(
      SigningPack before, Collection<UUID> chosen, Collection<UUID> added) {
    return before.requests().stream()
        .filter(one ->
            chosen.contains(one.oldPractice().id()) && !added.contains(one.oldPractice().id()))
        .filter(one -> one.staying() != null && added.contains(one.staying().id()))
        .<PackResult>map(one -> new PackResult.Merged(one.oldPractice(), one.staying()))
        .findFirst();
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, "A Request", work);
  }

  private LocalDate today(Connection connection) throws SQLException {
    return TimeZones.today(connection, clock.instant());
  }

  private static boolean hasUnknown(Connection connection, Collection<UUID> chosen)
      throws SQLException {
    return Directory.entries(connection, chosen).size() < new HashSet<>(chosen).size();
  }

  private void recordChange(Connection connection, Actor actor, UUID id, Set<PackPart> changed)
      throws SQLException {
    history.record(
        connection,
        HistoryEvent.SIGNING_PACK_CHANGED,
        actor,
        id,
        Detail.of(Detail.Name.CHANGED, changed));
  }

  private static Set<PackPart> changes(
      SigningPack before, PatientDetails after, LocalDate appointment, Set<UUID> chosen) {
    var changed = EnumSet.noneOf(PackPart.class);
    var patient = before.patient();
    addWhenDifferent(changed, PackPart.NAME, patient.name(), after.name());
    addWhenDifferent(changed, PackPart.DATE_OF_BIRTH, patient.dateOfBirth(), after.dateOfBirth());
    addWhenDifferent(changed, PackPart.PREVIOUS_NAME, patient.previousName(), after.previousName());
    addWhenDifferent(changed, PackPart.EMAIL, patient.email(), after.email());
    addWhenDifferent(changed, PackPart.PHONE, patient.phone(), after.phone());
    addWhenDifferent(
        changed, PackPart.SOMEONE_ELSE_SIGNS, patient.someoneElseSigns(), after.someoneElseSigns());
    addWhenDifferent(changed, PackPart.APPOINTMENT, before.appointment(), appointment);
    addWhenDifferent(changed, PackPart.OLD_PRACTICES, before.chosen(), chosen);
    return changed;
  }

  private static void addWhenDifferent(
      Set<PackPart> changed, PackPart part, Object before, Object after) {
    if (!Objects.equals(before, after)) {
      changed.add(part);
    }
  }
}
