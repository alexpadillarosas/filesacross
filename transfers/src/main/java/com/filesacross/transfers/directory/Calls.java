package com.filesacross.transfers.directory;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.RefusedException;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.outside.OutsideEntry;
import com.filesacross.core.outside.OutsideLog;
import com.filesacross.core.people.SamePerson;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.transfers.directory.CallRows.Found;
import com.filesacross.transfers.directory.CallRows.Row;
import com.filesacross.transfers.directory.RecordedCall.CallState;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * How the address of an Old Practice is confirmed: somebody of a checked practice calls its listed
 * number. Whoever added that number needs a second person, who finds it on the web page. The gate
 * has already said that this is allowed. Another practice learns only the address and the day, and
 * never who confirmed it.
 *
 * <p>When emails to the address came back, a call can confirm the same one again. That goes on when
 * the practice can start nothing new, because it is for what is open. So whether a call is one of
 * these is asked here, and then the gate again for every other one.
 */
@ApplicationScoped
public class Calls {

  /** The value of {@link Setting#WHO_MAY_CONFIRM} with which no practice's word is enough. */
  private static final int ONLY_SUPER_ADMIN = 2;

  /** Of one list. */
  private static final int MOST = 50;

  /**
   * @param more whether others wait too
   * @param onlySuperAdmin whether nobody of the practice can decide about them now
   */
  public record Waiting(List<RecordedCall> calls, boolean more, boolean onlySuperAdmin) {}

  /** For the Super Admin, who sees which practice it was. */
  public record OfPractice(UUID practice, String practiceName, RecordedCall call) {}

  /**
   * @param more whether there are others after these
   */
  public record OfEveryPractice(List<OfPractice> calls, boolean more) {}

  private final Transactions transactions;
  private final Gate gate;
  private final History history;
  private final OutsideLog log;
  private final Clock clock;

  public Calls(Transactions transactions, Gate gate, History history, OutsideLog log, Clock clock) {
    this.log = log;
    this.transactions = transactions;
    this.gate = gate;
    this.history = history;
    this.clock = clock;
  }

  /** Nothing when there is no such entry. */
  public Optional<OldPractice> find(PracticeScope scope, UUID person, UUID entry) {
    return run(
        scope,
        connection -> {
          var found = DirectoryRows.withIds(connection, List.of(entry)).get(entry);
          return found == null
              ? Optional.empty()
              : Optional.of(overview(connection, found, person));
        });
  }

  /**
   * What waits for a second person in the own practice, the oldest first.
   *
   * @param before the call after which to go on, or null for the oldest ones
   */
  public Waiting waiting(PracticeScope scope, UUID person, UUID before) {
    return run(
        scope,
        connection -> {
          var rows = CallRows.waiting(connection, before, MOST + 1);
          return new Waiting(
              CallRows.shown(connection, rows.stream().limit(MOST).toList(), Optional.of(person)),
              rows.size() > MOST,
              onlySuperAdminConfirms(connection));
        });
  }

  /**
   * SQL: whether a call of the practice about an entry waits for somebody's decision.
   *
   * @param entry as SQL
   */
  public static String isWaiting(String entry) {
    return CallRows.isWaiting(entry);
  }

  /**
   * SQL: when a call about an address that was stopped was decided the last time, or null.
   *
   * @param entry as SQL
   */
  public static String lastEndedAgain(String entry) {
    return CallRows.lastEndedAgain(entry);
  }

  /**
   * Every call that this person can decide about now, the oldest first. Not their own, whatever
   * role or account they had then, and not one that only the Super Admin can confirm.
   *
   * @param caller the same person with the condition of the practice
   */
  public static List<AddressTask> toDecide(
      Connection connection, Gate gate, Caller.Person caller, UUID person, Instant now)
      throws SQLException {
    var mayDecide =
        isAllowed(gate, caller, Action.DECIDE_SHARED_ENTRY_CALL, Action.CONFIRM_SHARED_ENTRY);
    var mayDecideAgain =
        isAllowed(gate, caller, Action.DECIDE_ADDRESS_AGAIN, Action.TAKE_ADDRESS_AGAIN);
    if (!mayDecide && !mayDecideAgain || onlySuperAdminConfirms(connection)) {
      return List.of();
    }
    var rows =
        CallRows.waiting(connection, null, Integer.MAX_VALUE).stream()
            .filter(row -> row.aboutMark() == null ? mayDecide : mayDecideAgain)
            .toList();
    var own =
        SamePerson.among(connection, rows.stream().map(Row::calledBy).distinct().toList(), person);
    var others = new ArrayList<Row>();
    for (var row : rows) {
      // What decide asks before it says yes. Only few calls wait at a practice.
      if (!own.contains(row.calledBy())
          && !onlySuperAdminDecides(connection, row, now)
          && refusal(connection, row, now).isEmpty()) {
        others.add(row);
      }
    }
    var entries = DirectoryRows.withIds(connection, others.stream().map(Row::entry).toList());
    return others.stream()
        .map(row -> new AddressTask(row.id(), entries.get(row.entry()), row.calledAt()))
        .toList();
  }

  /**
   * @param byPerson what the person does
   * @param forEverybody what follows from it, which needs more of the practice
   */
  static boolean isAllowed(Gate gate, Caller.Person caller, Action byPerson, Action forEverybody) {
    return gate.decide(caller, byPerson) == Decision.ALLOWED
        && gate.decide(new Caller.Worker(caller.practice()), forEverybody) == Decision.ALLOWED;
  }

  /** A choice of the Super Admin. Calls that wait because of it still wait when it changes back. */
  static boolean onlySuperAdminConfirms(Connection connection) throws SQLException {
    return SettingValues.choice(connection, Setting.WHO_MAY_CONFIRM) == ONLY_SUPER_ADMIN;
  }

  /** What would be saved. It saves nothing. */
  public CallResult check(PracticeScope scope, SignedIn who, UUID entry, NewCall.Typed typed) {
    var checked = NewCall.check(typed);
    if (!checked.wrong().isEmpty()) {
      return new CallResult.Wrong(checked.wrong());
    }
    return run(
        scope,
        connection -> {
          if (DirectoryRows.withIds(connection, List.of(entry)).isEmpty()) {
            return new CallResult.NotFound();
          }
          PracticeLock.check(
              connection, clock, who, recording(problemOf(connection, entry, clock.instant())));
          return refusal(connection, entry, checked.call().email(), clock.instant())
              .orElseGet(() -> new CallResult.CanBeRecorded(checked.call()));
        });
  }

  /**
   * The address is the one of the entry at once, unless the caller added the number too, or only
   * the Super Admin confirms. A call of the same practice that waited before is over, so nobody is
   * stuck with a wrong address.
   *
   * @param form the same each time that this form is sent
   */
  public CallResult record(
      PracticeScope scope, SignedIn who, UUID form, UUID entry, NewCall.Typed typed) {
    var checked = NewCall.check(typed);
    if (!checked.wrong().isEmpty()) {
      return new CallResult.Wrong(checked.wrong());
    }
    return run(scope, connection -> record(connection, who, form, entry, checked.call()));
  }

  private CallResult record(
      Connection connection, SignedIn who, UUID form, UUID wanted, NewCall call)
      throws SQLException {
    PracticeLock.hold(connection, clock, who, Action.CONFIRM_ADDRESS_AGAIN);
    var entry = DirectoryRows.withIds(connection, List.of(wanted)).get(wanted);
    if (entry == null) {
      return new CallResult.NotFound();
    }
    var earlier = CallRows.ofForm(connection, form);
    if (earlier.isPresent()) {
      return earlier.get().entry().equals(wanted) && earlier.get().call().equals(call)
          ? done(connection, earlier.get().id(), who.person())
          : new CallResult.FormUsed();
    }
    PracticeLock.check(
        connection, clock, who, recording(problemOf(connection, wanted, clock.instant())));
    var refusal = refusal(connection, wanted, call.email(), clock.instant());
    if (refusal.isPresent()) {
      return refusal.get();
    }
    var wait = CallRows.waitUntil(connection, clock.instant());
    if (wait.isPresent()) {
      return new CallResult.Limit(wait.get());
    }
    var isByCaller = Additions.isBy(connection, wanted, who.person());
    var before = CallRows.waitingFor(connection, wanted);
    Additions.holdPerson(connection, who.person());
    Addresses.hold(connection, wanted);
    Addresses.holdMailbox(connection, call.email());
    // All of it can have changed while this waited.
    var problem = problemOf(connection, wanted, clock.instant());
    PracticeLock.check(connection, clock, who, recording(problem));
    var refusalNow = refusal(connection, wanted, call.email(), clock.instant());
    if (refusalNow.isPresent()) {
      return refusalNow.get();
    }
    var needsSecond =
        isByCaller || onlySuperAdminConfirms(connection) || onlySuperAdminConfirms(problem);
    var now = clock.instant();
    if (before.isPresent()) {
      CallRows.end(connection, before.get().id(), CallState.OVERTAKEN, now, null, null);
      record(connection, HistoryEvent.SHARED_ENTRY_CALL_OVERTAKEN, who, wanted);
    }
    var mark = Addresses.markOf(connection, wanted);
    var isAgain = problem.isPresent();
    var state = CallState.OVERTAKEN;
    if (isAgain) {
      state = needsSecond ? CallState.WAITING : CallState.CONFIRMED;
    } else if (mark == null) {
      state = needsSecond ? CallState.WAITING : confirm(connection, wanted, call, now);
    }
    var id = Ids.next(now);
    CallRows.add(
        connection,
        id,
        form,
        entry,
        call,
        who.person(),
        now,
        needsSecond,
        isAgain ? mark : null,
        state);
    if (isAgain && state == CallState.CONFIRMED) {
      confirmAgain(connection, wanted, call, now);
    }
    record(connection, HistoryEvent.SHARED_ENTRY_CALLED, who, wanted);
    recordEnd(connection, state, who, wanted);
    return done(connection, id, who.person());
  }

  /** What recording a call is for the gate, for an entry with or without this problem. */
  private static Action recording(Optional<SendingAddress.None> problem) {
    return problem.isPresent() ? Action.CONFIRM_ADDRESS_AGAIN : Action.RECORD_SHARED_ENTRY_CALL;
  }

  /** Why nothing is sent to the address of an entry any more, or nothing. */
  private static Optional<SendingAddress.None> problemOf(
      Connection connection, UUID entry, Instant now) throws SQLException {
    return switch (Addresses.of(connection, entry, now)) {
      case SendingAddress.None.RETURNED -> Optional.of(SendingAddress.None.RETURNED);
      case SendingAddress.None.COMPLAINT -> Optional.of(SendingAddress.None.COMPLAINT);
      case SendingAddress _ -> Optional.empty();
    };
  }

  /**
   * Whether a call is never enough to confirm such an address again. Somebody at the Old Practice
   * didn't want our emails, so the Super Admin looks at it too. This is D-84, open. The database
   * has the same rule.
   */
  private static boolean onlySuperAdminConfirms(Optional<SendingAddress.None> problem) {
    return problem.filter(SendingAddress.None.COMPLAINT::equals).isPresent();
  }

  /**
   * By a second person of the own practice, who opened the web page.
   *
   * @param isListed whether it shows the number. Otherwise the address is dropped
   */
  public CallResult decide(PracticeScope scope, SignedIn who, UUID call, boolean isListed) {
    return run(
        scope,
        connection -> decide(connection, who, Action.DECIDE_ADDRESS_AGAIN, false, call, isListed));
  }

  /** The same by the Super Admin, for a call of any practice. */
  public CallResult decideAsSuperAdmin(
      SignedIn superAdmin, UUID practice, UUID call, boolean isListed) {
    var scope =
        transactions.run(PracticeScope.NONE, connection -> Lookups.practice(connection, practice));
    if (scope.isEmpty()) {
      return new CallResult.NotFound();
    }
    return run(
        scope.get(),
        connection ->
            decide(
                connection,
                superAdmin,
                Action.DECIDE_SHARED_ENTRY_CALL_OF_PRACTICE,
                true,
                call,
                isListed));
  }

  private CallResult decide(
      Connection connection,
      SignedIn who,
      Action action,
      boolean isSuperAdmin,
      UUID wanted,
      boolean isListed)
      throws SQLException {
    PracticeLock.hold(connection, clock, who, action);
    var found = CallRows.withId(connection, wanted);
    if (found.isEmpty()) {
      return new CallResult.NotFound();
    }
    var call = found.get();
    var isAgain = call.aboutMark() != null;
    if (!isSuperAdmin && !isAgain) {
      PracticeLock.check(connection, clock, who, Action.DECIDE_SHARED_ENTRY_CALL);
    }
    // One that was decided before, perhaps by a try whose answer was lost, stays so.
    if (call.state() == CallState.WAITING
        && !isSuperAdmin
        && onlySuperAdminDecides(connection, call, clock.instant())) {
      return new CallResult.OnlySuperAdmin();
    }
    if (SamePerson.is(connection, call.calledBy(), who.person())) {
      return new CallResult.SecondPersonNeeded();
    }
    if (call.state() != CallState.WAITING) {
      return isSameDecision(call, who.person(), isListed)
          ? done(connection, wanted, who.person())
          : new CallResult.DecidedBefore();
    }
    if (isListed) {
      onlyWhenPracticeMayConfirm(connection, isAgain);
      var refusal = refusal(connection, call, clock.instant());
      if (refusal.isPresent()) {
        return refusal.get();
      }
    }
    if (!isSuperAdmin) {
      Additions.holdPerson(connection, who.person());
    }
    Addresses.hold(connection, call.entry());
    Addresses.holdMailbox(connection, call.call().email());
    PracticeLock.check(
        connection, clock, who, isSuperAdmin || isAgain ? action : Action.DECIDE_SHARED_ENTRY_CALL);
    // It can have been changed while this waited.
    if (!isSuperAdmin && onlySuperAdminDecides(connection, call, clock.instant())) {
      return new CallResult.OnlySuperAdmin();
    }
    var state = CallState.NOT_LISTED;
    if (isListed) {
      onlyWhenPracticeMayConfirm(connection, isAgain);
      var refusal = refusal(connection, call, clock.instant());
      if (refusal.isPresent()) {
        return refusal.get();
      }
      if (!isAgain) {
        state = confirm(connection, call.entry(), call.call(), call.calledAt());
      } else {
        var isOver = CallRows.withId(connection, wanted).orElseThrow().isOver();
        state = isOver ? CallState.OVERTAKEN : CallState.CONFIRMED;
      }
    }
    CallRows.end(
        connection,
        wanted,
        state,
        clock.instant(),
        isSuperAdmin ? null : who.person(),
        isSuperAdmin ? who.person() : null);
    if (isAgain && state == CallState.CONFIRMED) {
      confirmAgain(connection, call.entry(), call.call(), call.calledAt());
    }
    recordEnd(connection, state, who, call.entry());
    return done(connection, wanted, who.person());
  }

  /** Whether nobody of the practice can decide about it now. */
  private static boolean onlySuperAdminDecides(Connection connection, Row call, Instant now)
      throws SQLException {
    return onlySuperAdminConfirms(connection)
        || call.aboutMark() != null
            && onlySuperAdminConfirms(problemOf(connection, call.entry(), now));
  }

  /** Why nobody can confirm it now, or nothing. As below, for one that was recorded before. */
  private static Optional<CallResult> refusal(Connection connection, Row call, Instant now)
      throws SQLException {
    if (call.aboutMark() == null) {
      // It isn't about what happened to the address since, whichever it is.
      return problemOf(connection, call.entry(), now).isPresent()
          ? Optional.of(new CallResult.AddressStopped())
          : refusal(connection, call.entry(), call.call().email(), now);
    }
    // One that is over ends as overtaken instead.
    return CallRows.withId(connection, call.id()).orElseThrow().isOver()
        ? Optional.empty()
        : refusal(connection, call.entry(), call.call().email(), now);
  }

  /** By a try whose answer was lost, or in another window. */
  private static boolean isSameDecision(Row call, UUID person, boolean isListed) {
    var isOfPerson = person.equals(call.decidedBy()) || person.equals(call.decidedByPlatform());
    return isOfPerson && isListed == (call.state() != CallState.NOT_LISTED);
  }

  /** The checks of the practice can have ended since the call, whoever decides about it. */
  void onlyWhenPracticeMayConfirm(Connection connection, boolean isAgain) throws SQLException {
    var decision =
        gate.decide(
            new Caller.Worker(PracticeStates.current(connection)),
            isAgain ? Action.TAKE_ADDRESS_AGAIN : Action.CONFIRM_SHARED_ENTRY);
    if (decision != Decision.ALLOWED) {
      throw new RefusedException(decision);
    }
  }

  /**
   * @param calledAt what everybody sees of it is the day, and not that of a decision
   */
  private static CallState confirm(
      Connection connection, UUID entry, NewCall call, Instant calledAt) throws SQLException {
    return Addresses.confirm(connection, entry, call.email(), TimeZones.today(connection, calledAt))
        ? CallState.CONFIRMED
        : CallState.OVERTAKEN;
  }

  /** After the call was written down, because it is the proof. As above. */
  private void confirmAgain(Connection connection, UUID entry, NewCall call, Instant calledAt)
      throws SQLException {
    var day = TimeZones.today(connection, calledAt);
    for (var one : Addresses.confirmAgain(connection, entry, call.email(), day)) {
      log.add(connection, OutsideEntry.Kind.ADDRESS_CONFIRMED_AGAIN, one.entry(), one.mark());
    }
  }

  /**
   * Why no call can confirm this address for this entry, or nothing. Only what it says after {@link
   * Addresses#hold} and {@link Addresses#holdMailbox} counts.
   */
  private static Optional<CallResult> refusal(
      Connection connection, UUID entry, String email, Instant now) throws SQLException {
    return switch (Addresses.of(connection, entry, now)) {
      case SendingAddress.None.POSSIBLE_DUPLICATE -> Optional.of(new CallResult.Doubtful());
      case SendingAddress.None.MERGED -> Optional.of(new CallResult.Merged());
      case SendingAddress.None.REJECTED -> Optional.of(new CallResult.Rejected());
      case SendingAddress.None.RETURNED, SendingAddress.None.COMPLAINT -> {
        if (!ChangeRows.current(connection, entry).orElseThrow().email().equals(email)) {
          yield Optional.of(new CallResult.AddressStopped());
        }
        // Its proof would be gone, because the address gets another mark.
        yield Addresses.isMailboxOnHold(connection, email, now)
            ? Optional.of(new CallResult.ChangeProposed())
            : Optional.empty();
      }
      // An address that somebody wants to replace is still the one of the entry.
      case SendingAddress.None.NOT_CONFIRMED,
          SendingAddress.None.WAITS_FOR_SECOND_PERSON,
          SendingAddress.None.CHANGE_PROPOSED ->
          stoppedElsewhere(connection, email);
      case SendingAddress.Confirmed _ -> stoppedElsewhere(connection, email);
    };
  }

  private static Optional<CallResult> stoppedElsewhere(Connection connection, String email)
      throws SQLException {
    return Addresses.isStopped(connection, email)
        ? Optional.of(new CallResult.EmailStopped())
        : Optional.empty();
  }

  private void recordEnd(Connection connection, CallState state, SignedIn who, UUID entry)
      throws SQLException {
    switch (state) {
      case CONFIRMED -> record(connection, HistoryEvent.SHARED_ENTRY_CONFIRMED, who, entry);
      case NOT_LISTED -> record(connection, HistoryEvent.SHARED_ENTRY_NOT_LISTED, who, entry);
      case OVERTAKEN -> record(connection, HistoryEvent.SHARED_ENTRY_CALL_OVERTAKEN, who, entry);
      case WAITING -> {
        // The call has its own entry in the History.
      }
    }
  }

  private void record(Connection connection, HistoryEvent event, SignedIn who, UUID entry)
      throws SQLException {
    history.record(connection, event, Actor.person(who.person()), entry);
  }

  /** What became of exactly this call, whatever the practice did besides. */
  private CallResult done(Connection connection, UUID call, UUID person) throws SQLException {
    var row = CallRows.withId(connection, call).orElseThrow();
    var shown = CallRows.shown(connection, List.of(row), Optional.of(person)).getFirst();
    return new CallResult.Done(overview(connection, shown.entry(), person, shown), shown);
  }

  OldPractice overview(Connection connection, DirectoryEntry entry, UUID person)
      throws SQLException {
    var last = CallRows.lastFor(connection, entry.id());
    var shown = CallRows.shown(connection, last.stream().toList(), Optional.of(person));
    return overview(connection, entry, person, shown.isEmpty() ? null : shown.getFirst());
  }

  private OldPractice overview(
      Connection connection, DirectoryEntry entry, UUID person, RecordedCall call)
      throws SQLException {
    var now = clock.instant();
    var isOnlySuperAdmin = onlySuperAdminConfirms(connection);
    // Only a call that waits says so, because it says more about what happened to the address.
    var waitsForSuperAdmin =
        call != null
            && call.state() == CallState.WAITING
            && onlySuperAdminConfirms(problemOf(connection, entry.id(), now));
    var change = ChangeRows.lastFor(connection, entry.id()).stream().toList();
    var staying = entry.sameAs();
    return new OldPractice(
        entry,
        staying == null ? null : DirectoryRows.withIds(connection, List.of(staying)).get(staying),
        Addresses.of(connection, entry.id(), now),
        Addresses.isOnHold(connection, entry.id(), now),
        PracticeStates.current(connection).missingChecks(),
        Additions.typedEmail(connection, entry.id()).orElse(null),
        Additions.isBy(connection, entry.id(), person),
        isOnlySuperAdmin || waitsForSuperAdmin,
        call,
        ChangeRows.shown(connection, change, person, now, isOnlySuperAdmin).stream()
            .findFirst()
            .orElse(null));
  }

  /**
   * For the Super Admin: what waits for a second person in any practice, the oldest first.
   *
   * @param before the call after which to go on, or null for the oldest ones
   */
  public OfEveryPractice waitingOfEveryPractice(UUID before) {
    return ofEveryPractice(true, before);
  }

  /**
   * For the Super Admin: every other call of every practice, the newest first.
   *
   * @param before the call after which to go on, or null for the newest ones
   */
  public OfEveryPractice endedOfEveryPractice(UUID before) {
    return ofEveryPractice(false, before);
  }

  /** The lookup gives only IDs. Each practice is read in a transaction of its own (AD-3). */
  private OfEveryPractice ofEveryPractice(boolean waiting, UUID before) {
    var found =
        run(
            PracticeScope.PLATFORM,
            connection -> CallRows.ofEveryPractice(connection, waiting, before, MOST + 1));
    var wanted = found.stream().limit(MOST).toList();
    var calls = new HashMap<UUID, OfPractice>();
    wanted.stream()
        .collect(Collectors.groupingBy(Found::practice))
        .forEach((practice, ofPractice) ->
            read(practice, ofPractice).forEach(one -> calls.put(one.call().id(), one)));
    return new OfEveryPractice(
        wanted.stream().map(one -> calls.get(one.id())).flatMap(Stream::ofNullable).toList(),
        found.size() > MOST);
  }

  private List<OfPractice> read(UUID practice, List<Found> wanted) {
    return run(
        PracticeScope.of(practice),
        connection -> {
          var name = Identities.standing(connection).now().name();
          var rows = CallRows.withIds(connection, wanted.stream().map(Found::id).toList());
          return CallRows.shown(connection, rows, Optional.empty()).stream()
              .map(call -> new OfPractice(practice, name, call))
              .toList();
        });
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, "The Directory", work);
  }
}
