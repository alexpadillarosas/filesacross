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
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.outside.OutsideEntry;
import com.filesacross.core.outside.OutsideLog;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.practices.WhenSuspended;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.transfers.directory.ChangeRows.Current;
import com.filesacross.transfers.directory.ChangeRows.Decider;
import com.filesacross.transfers.directory.ChangeRows.Found;
import com.filesacross.transfers.directory.ChangeRows.Row;
import com.filesacross.transfers.directory.ChangeRows.Stored;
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
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * How the address of an Old Practice is replaced (AD-14). Somebody of a checked practice calls its
 * listed number and is given another address. That is only a proposal, which puts every open
 * Request to the old address on hold, in every practice. A second person approves it, and then
 * nothing that was sent to the old address works any more. When it is rejected, taken back or
 * nobody decides in time, everything goes on, and lives longer by that time. The gate has already
 * said that this is allowed.
 *
 * <p>Another practice learns only that a change is proposed, and never by whom.
 *
 * <p>Everything here is short, because every practice can wait for the entry: no Request is
 * touched. What must be written down about them comes later, in a transaction for each.
 */
@ApplicationScoped
public class Changes implements WhenSuspended {

  /** Of one list. */
  private static final int MOST = 50;

  /**
   * For the Super Admin, who sees which practice it was.
   *
   * @param requests how many open Requests wait for the decision, or, once the address was
   *     replaced, how many went to the new one. After a wrong approval, somebody must hear of those
   * @param practices of how many practices those are
   * @param isSharedAddress whether another entry has the new address too
   */
  public record OfPractice(
      UUID practice,
      String practiceName,
      ProposedChange change,
      int requests,
      int practices,
      boolean isSharedAddress) {}

  /**
   * @param more whether there are others after these
   */
  public record OfEveryPractice(List<OfPractice> changes, boolean more) {}

  /**
   * One that a job must look at. Which practice it belongs to is the first thing to know about it.
   */
  public record Due(UUID id, UUID practice) {}

  private final Transactions transactions;
  private final Calls calls;
  private final ChangeEmails emails;
  private final Gate gate;
  private final History history;
  private final OutsideLog log;
  private final Clock clock;

  public Changes(
      Transactions transactions,
      Calls calls,
      ChangeEmails emails,
      Gate gate,
      History history,
      OutsideLog log,
      Clock clock) {
    this.transactions = transactions;
    this.calls = calls;
    this.emails = emails;
    this.gate = gate;
    this.history = history;
    this.log = log;
    this.clock = clock;
  }

  /** What nobody has decided yet in the own practice, the oldest first. */
  public List<ProposedChange> waiting(PracticeScope scope, UUID person) {
    return run(
        scope,
        connection -> {
          var now = clock.instant();
          var rows =
              ChangeRows.pending(connection).stream().filter(row -> row.isPending(now)).toList();
          return ChangeRows.shown(
              connection, rows, person, now, Calls.onlySuperAdminConfirms(connection));
        });
  }

  /**
   * Every proposal that this person can decide about now, the oldest first. As {@link
   * Calls#toDecide}, and not once a second person of the practice has approved it.
   */
  public static List<AddressTask> toDecide(
      Connection connection, Gate gate, Caller.Person caller, UUID person, Instant now)
      throws SQLException {
    if (!Calls.isAllowed(
            gate, caller, Action.DECIDE_SHARED_ENTRY_CHANGE, Action.CONFIRM_SHARED_ENTRY)
        || Calls.onlySuperAdminConfirms(connection)) {
      return List.of();
    }
    var rows =
        ChangeRows.toDecide(connection, person).stream().filter(row -> row.isPending(now)).toList();
    var entries = DirectoryRows.withIds(connection, rows.stream().map(Row::entry).toList());
    return rows.stream()
        .map(row -> new AddressTask(row.id(), entries.get(row.entry()), row.proposedAt()))
        .toList();
  }

  /** What would be saved. It saves nothing. */
  public ChangeResult check(PracticeScope scope, UUID entry, NewCall.Typed typed) {
    var checked = NewCall.check(typed);
    if (!checked.wrong().isEmpty()) {
      return new ChangeResult.Wrong(checked.wrong());
    }
    return run(
        scope,
        connection -> {
          if (DirectoryRows.withIds(connection, List.of(entry)).isEmpty()) {
            return new ChangeResult.NotFound();
          }
          var refusal = refusal(connection, entry, checked.call().email(), null, clock.instant());
          return refusal.isPresent()
              ? refusal.get()
              : new ChangeResult.CanBeProposed(
                  ChangeRows.current(connection, entry).orElseThrow().email(), checked.call());
        });
  }

  /**
   * From its commit on, everything that was sent to the old address is on hold, because every use
   * asks. The address itself stays as it is.
   *
   * @param form the same each time that this form is sent
   * @param shown the address that whoever proposes this saw and wants to replace
   */
  public ChangeResult propose(
      PracticeScope scope, SignedIn who, UUID form, UUID entry, String shown, NewCall.Typed typed) {
    var checked = NewCall.check(typed);
    if (!checked.wrong().isEmpty()) {
      return new ChangeResult.Wrong(checked.wrong());
    }
    endOverdue(entry);
    return run(scope, connection -> propose(connection, who, form, entry, shown, checked.call()));
  }

  /**
   * One whose time is over blocks nothing, but the database takes no other one beside it until it
   * is written down that it ended. That can be one of another practice, so it happens as in the
   * job, in its own practice and before this one is held.
   */
  private void endOverdue(UUID entry) {
    run(PracticeScope.NONE, c -> ChangeRows.due(c, clock.instant(), null, entry))
        .forEach(this::act);
  }

  private ChangeResult propose(
      Connection connection, SignedIn who, UUID form, UUID wanted, String shown, NewCall call)
      throws SQLException {
    PracticeLock.hold(connection, clock, who, Action.PROPOSE_SHARED_ENTRY_CHANGE);
    var entry = DirectoryRows.withIds(connection, List.of(wanted)).get(wanted);
    if (entry == null) {
      return new ChangeResult.NotFound();
    }
    var earlier = ChangeRows.ofForm(connection, form);
    if (earlier.isPresent()) {
      return earlier.get().entry().equals(wanted) && earlier.get().call().equals(call)
          ? done(connection, earlier.get().id(), who.person(), clock.instant())
          : new ChangeResult.FormUsed();
    }
    var refusal = refusal(connection, wanted, call.email(), shown, clock.instant());
    if (refusal.isPresent()) {
      return refusal.get();
    }
    var wait = CallRows.waitUntil(connection, clock.instant());
    if (wait.isPresent()) {
      return new ChangeResult.Limit(wait.get());
    }
    var before = CallRows.waitingFor(connection, wanted);
    Additions.holdPerson(connection, who.person());
    Addresses.hold(connection, wanted);
    holdMailboxes(connection, call.email(), ChangeRows.current(connection, wanted));
    PracticeLock.check(connection, clock, who, Action.PROPOSE_SHARED_ENTRY_CHANGE);
    // It can have been changed while this waited.
    var now = clock.instant();
    var refusalNow = refusal(connection, wanted, call.email(), shown, now);
    if (refusalNow.isPresent()) {
      return refusalNow.get();
    }
    var id = Ids.next(now);
    if (!ChangeRows.add(
        connection,
        id,
        form,
        entry,
        call,
        ChangeRows.current(connection, wanted).orElseThrow(),
        who.person(),
        now,
        now.plus(SettingValues.time(connection, Setting.CHANGE_REMINDER)),
        now.plus(SettingValues.time(connection, Setting.CHANGE_TIME_OUT)))) {
      // Its time ended just now, after this looked for one. The next try ends it.
      return new ChangeResult.OneWaits();
    }
    if (before.isPresent()) {
      CallRows.end(connection, before.get().id(), CallState.OVERTAKEN, now, null, null);
      record(connection, HistoryEvent.SHARED_ENTRY_CALL_OVERTAKEN, by(who), wanted);
    }
    record(connection, HistoryEvent.SHARED_ENTRY_CHANGE_PROPOSED, by(who), wanted);
    return done(connection, id, who.person(), now);
  }

  /** In one order for everybody, because two proposals can want to swap two addresses. */
  private static void holdMailboxes(Connection connection, String email, Optional<Current> replaced)
      throws SQLException {
    var both = new TreeSet<String>();
    both.add(email);
    replaced.ifPresent(current -> both.add(current.email()));
    for (var one : both) {
      Addresses.holdMailbox(connection, one);
    }
  }

  /**
   * Why nobody can propose this address for this entry, or nothing. As {@link Calls}.
   *
   * @param shown the address that somebody saw as the one of now, or null when this shows it
   */
  private Optional<ChangeResult> refusal(
      Connection connection, UUID entry, String email, String shown, Instant now)
      throws SQLException {
    var current = ChangeRows.current(connection, entry);
    if (isDoubtful(connection, entry, now)) {
      return Optional.of(new ChangeResult.Doubtful());
    }
    if (current.isEmpty()) {
      return Optional.of(new ChangeResult.NothingToReplace());
    }
    if (shown != null && !current.get().email().equals(shown)) {
      return Optional.of(new ChangeResult.AddressChanged());
    }
    if (Addresses.isOnHold(connection, entry, now)) {
      return Optional.of(new ChangeResult.OneWaits());
    }
    if (current.get().email().equals(email)) {
      return Optional.of(new ChangeResult.SameAddress());
    }
    if (ChangeRows.isOwnEmail(connection, email)) {
      return Optional.of(new ChangeResult.OwnEmail());
    }
    return Addresses.isStopped(connection, email)
        ? Optional.of(new ChangeResult.EmailStopped())
        : Optional.empty();
  }

  private static boolean isDoubtful(Connection connection, UUID entry, Instant now)
      throws SQLException {
    return switch (Addresses.of(connection, entry, now)) {
      // One of the last two never had an address that anybody could replace.
      case SendingAddress.None.POSSIBLE_DUPLICATE,
          SendingAddress.None.MERGED,
          SendingAddress.None.REJECTED ->
          true;
      case SendingAddress _ -> false;
    };
  }

  /**
   * By a second person of the own practice, who should call the Old Practice too. An approval can
   * wait for the Super Admin.
   */
  public ChangeResult decide(PracticeScope scope, SignedIn who, UUID change, boolean isApproved) {
    return run(
        scope,
        connection ->
            decide(connection, who, Action.DECIDE_SHARED_ENTRY_CHANGE, false, change, isApproved));
  }

  /** By the Super Admin, for a proposal of any practice, alone or after its second person. */
  public ChangeResult decideAsSuperAdmin(
      SignedIn superAdmin, UUID practice, UUID change, boolean isApproved) {
    return ofPractice(
        practice,
        connection ->
            decide(
                connection,
                superAdmin,
                Action.DECIDE_SHARED_ENTRY_CHANGE_OF_PRACTICE,
                true,
                change,
                isApproved));
  }

  private ChangeResult ofPractice(UUID practice, Transactions.Work<ChangeResult> work) {
    return transactions
        .run(PracticeScope.NONE, connection -> Lookups.practice(connection, practice))
        .map(scope -> run(scope, work))
        .orElseGet(ChangeResult.NotFound::new);
  }

  private ChangeResult decide(
      Connection connection,
      SignedIn who,
      Action action,
      boolean isSuperAdmin,
      UUID wanted,
      boolean isApproved)
      throws SQLException {
    PracticeLock.hold(connection, clock, who, action);
    var found = ChangeRows.withId(connection, wanted);
    if (found.isEmpty()) {
      return new ChangeResult.NotFound();
    }
    var entry = found.get().entry();
    if (!isSuperAdmin) {
      Additions.holdPerson(connection, who.person());
    }
    Addresses.hold(connection, entry);
    if (isApproved) {
      holdMailboxes(connection, found.get().call().email(), ChangeRows.current(connection, entry));
    }
    PracticeLock.check(connection, clock, who, action);
    // Only now, because the time can have ended while this waited, and a reversal in another
    // practice, which holds only the entry, can have rejected it. And only once, because the time
    // could end between two readings.
    var now = clock.instant();
    var change = ChangeRows.withId(connection, wanted).orElseThrow();
    // Staff who proposed it take it back. Only the Super Admin can also reject the own one.
    if ((isApproved || !isSuperAdmin)
        && ChangeRows.isSamePerson(connection, change.proposedBy(), who.person())) {
      return new ChangeResult.SecondPersonNeeded();
    }
    if (isSameDecision(change, who.person(), isSuperAdmin, isApproved)) {
      return done(connection, wanted, who.person(), now);
    }
    // Once a second person of the practice has approved it, only the Super Admin decides.
    if (!change.isPending(now) || !isSuperAdmin && change.secondBy() != null) {
      return new ChangeResult.DecidedBefore();
    }
    if (!isSuperAdmin && Calls.onlySuperAdminConfirms(connection)) {
      return new ChangeResult.OnlySuperAdmin();
    }
    var decider = decider(change, who, isSuperAdmin);
    if (!isApproved) {
      end(connection, change, Stored.REJECTED, now, decider, by(who));
      return done(connection, wanted, who.person(), now);
    }
    calls.onlyWhenPracticeMayConfirm(connection, false);
    if (isDoubtful(connection, entry, now)) {
      return new ChangeResult.Doubtful();
    }
    // It can have become one of the practice since it was proposed.
    if (ChangeRows.isOwnEmail(connection, change.call().email())) {
      return new ChangeResult.OwnEmail();
    }
    if (Addresses.isStopped(connection, change.call().email())) {
      return new ChangeResult.EmailStopped();
    }
    if (!isSuperAdmin && needsSuperAdmin(connection, change)) {
      ChangeRows.decide(connection, wanted, Stored.PENDING, now, decider);
      record(connection, HistoryEvent.SHARED_ENTRY_CHANGE_SECONDED, by(who), entry);
      // The practice has done its part, so nobody there is reminded any more.
      emails.stopReminding(connection, wanted, false);
    } else {
      takeEffect(connection, change, now, decider, who);
    }
    return done(connection, wanted, who.person(), now);
  }

  /**
   * Whether the word of a second person of the practice isn't enough. It is asked when they
   * approve, under the lock of the entry, so nothing more can be sent to the old address. When the
   * Super Admin must approve every change, this always says yes. That is D-81, open.
   *
   * <p>After a reversal it is always yes for that entry: two people of a practice were wrong about
   * it once.
   */
  private static boolean needsSuperAdmin(Connection connection, Row change) throws SQLException {
    return Calls.onlySuperAdminConfirms(connection) || ChangeRows.isRisky(connection, change);
  }

  private static Decider decider(Row change, SignedIn who, boolean isSuperAdmin) {
    if (!isSuperAdmin) {
      return new Decider(who.person(), null, null);
    }
    return change.secondBy() == null
        ? new Decider(null, who.person(), null)
        : new Decider(null, null, who.person());
  }

  /** By a try whose answer was lost, or in another window. */
  private static boolean isSameDecision(
      Row change, UUID person, boolean isSuperAdmin, boolean isApproved) {
    var isOfPerson =
        isSuperAdmin
            ? person.equals(change.secondByPlatform()) || person.equals(change.platformBy())
            : person.equals(change.secondBy());
    if (!isOfPerson) {
      return false;
    }
    // The Super Admin can have rejected what this person approved.
    var hasApproved =
        change.state() != Stored.REJECTED || !isSuperAdmin && change.platformBy() != null;
    return hasApproved == isApproved;
  }

  /**
   * The entry has its new address, and only that one. The old one gets another mark with it, so
   * nothing that was sent before works from the commit on: no link, code, visit or remembered
   * browser, and no email that waits. Nothing is sent to the new address (Q-49).
   */
  private void takeEffect(
      Connection connection, Row change, Instant now, Decider decider, SignedIn who)
      throws SQLException {
    var before = ChangeRows.current(connection, change.entry()).orElseThrow();
    var isOldStopped = Addresses.isStopped(connection, before.email());
    ChangeRows.decide(connection, change.id(), Stored.APPROVED, now, decider);
    var mark =
        ChangeRows.replace(
            connection,
            change.entry(),
            change.oldMark(),
            change.call().email(),
            TimeZones.today(connection, change.proposedAt()));
    ChangeRows.noteNewMark(connection, change.id(), mark);
    emails.stopReminding(connection, change.id(), true);
    if (!isOldStopped) {
      emails.tellOldAddress(connection, change);
    }
    log.add(connection, OutsideEntry.Kind.ADDRESS_REPLACED, change.entry(), change.oldMark());
    record(connection, HistoryEvent.SHARED_ENTRY_CHANGE_APPROVED, by(who), change.entry());
  }

  /** By whoever proposed it, as long as it has no effect. It needs no checked practice. */
  public ChangeResult takeBack(PracticeScope scope, SignedIn who, UUID wanted) {
    return run(
        scope,
        connection -> {
          PracticeLock.hold(connection, clock, who, Action.TAKE_BACK_SHARED_ENTRY_CHANGE);
          var found = ChangeRows.withId(connection, wanted);
          if (found.isEmpty()) {
            return new ChangeResult.NotFound();
          }
          Addresses.hold(connection, found.get().entry());
          PracticeLock.check(connection, clock, who, Action.TAKE_BACK_SHARED_ENTRY_CHANGE);
          // As in a decision.
          var now = clock.instant();
          var change = ChangeRows.withId(connection, wanted).orElseThrow();
          if (!ChangeRows.isSamePerson(connection, change.proposedBy(), who.person())) {
            return new ChangeResult.NotTheProposer();
          }
          if (change.state() == Stored.TAKEN_BACK) {
            return done(connection, wanted, who.person(), now);
          }
          if (!change.isPending(now)) {
            return new ChangeResult.DecidedBefore();
          }
          end(connection, change, Stored.TAKEN_BACK, now, Decider.NOBODY, by(who));
          return done(connection, wanted, who.person(), now);
        });
  }

  /**
   * The entry has its earlier address again, because the approval was wrong. What was sent with it
   * before stays dead, and so does what went to the wrong one: the address has a third mark now. A
   * mailbox that was stopped comes back as that. Nobody gets an email.
   *
   * <p>After several changes, each can be reversed once the one after it was. Whatever waits for
   * this entry is rejected with it, in every practice, so that nobody can keep a wrong address by
   * proposing another one. The database does that, because no transaction sees another practice.
   */
  public ChangeResult reverse(SignedIn superAdmin, UUID practice, UUID wanted) {
    return ofPractice(
        practice,
        connection -> {
          PracticeLock.hold(connection, clock, superAdmin, Action.REVERSE_SHARED_ENTRY_CHANGE);
          var found = ChangeRows.withId(connection, wanted);
          if (found.isEmpty()) {
            return new ChangeResult.NotFound();
          }
          // Only its own practice decides about it, and that is held. So it stays as it is here,
          // unless it still waits, and then it can't be reversed anyway.
          var change = found.get();
          var entry = change.entry();
          Addresses.hold(connection, entry);
          holdMailboxes(connection, change.oldEmail(), ChangeRows.current(connection, entry));
          PracticeLock.check(connection, clock, superAdmin, Action.REVERSE_SHARED_ENTRY_CHANGE);
          var now = clock.instant();
          if (change.isReversed()) {
            return done(connection, wanted, superAdmin.person(), now);
          }
          var mark = Addresses.markOf(connection, entry);
          if (change.state() != Stored.APPROVED
              || !ChangeRows.isMarkSince(connection, change.newMark(), mark)) {
            return new ChangeResult.NotTheLast();
          }
          ChangeRows.reverse(connection, wanted, superAdmin.person(), now);
          ChangeRows.noteRestoredMark(
              connection,
              wanted,
              ChangeRows.replace(connection, entry, mark, change.oldEmail(), null));
          emails.forgetOldAddress(connection, wanted);
          log.add(connection, OutsideEntry.Kind.ADDRESS_REVERSED, entry, mark);
          record(connection, HistoryEvent.SHARED_ENTRY_CHANGE_REVERSED, by(superAdmin), entry);
          return done(connection, wanted, superAdmin.person(), now);
        });
  }

  /** Without an effect: the hold is over, and everything goes on. */
  private void end(
      Connection connection, Row change, Stored to, Instant now, Decider decider, Actor by)
      throws SQLException {
    var isOver = to == Stored.TIMED_OUT;
    ChangeRows.decide(
        connection,
        change.id(),
        to,
        // It held nothing up for longer, however late the job is.
        isOver ? change.decideBy() : now,
        decider);
    emails.stopReminding(connection, change.id(), true);
    record(
        connection,
        switch (to) {
          case REJECTED -> HistoryEvent.SHARED_ENTRY_CHANGE_REJECTED;
          case TAKEN_BACK -> HistoryEvent.SHARED_ENTRY_CHANGE_TAKEN_BACK;
          case TIMED_OUT -> HistoryEvent.SHARED_ENTRY_CHANGE_TIMED_OUT;
          case CANCELLED -> HistoryEvent.SHARED_ENTRY_CHANGE_CANCELLED;
          case PENDING, APPROVED -> throw new IllegalArgumentException(to + " isn't such an end");
        },
        by,
        change.entry());
  }

  /** The Requests are counted elsewhere, and a proposal is no work that waits. */
  @Override
  public int countOpen(Connection connection) {
    return 0;
  }

  /** It holds up other practices, and nobody of this one can decide about it now. */
  @Override
  public void suspended(Connection connection, Actor by) throws SQLException {
    var entries = ChangeRows.pending(connection).stream().map(Row::entry).toList();
    for (var entry : new TreeSet<>(entries)) {
      Addresses.hold(connection, entry);
    }
    // As in a decision.
    var now = clock.instant();
    for (var change : ChangeRows.pending(connection)) {
      if (change.isOver(now)) {
        end(connection, change, Stored.TIMED_OUT, now, Decider.NOBODY, Actor.JOB);
      } else {
        end(connection, change, Stored.CANCELLED, now, Decider.NOBODY, by);
      }
    }
  }

  /**
   * What a job must remind of or end now, of every practice, in the order of their IDs.
   *
   * @param after the one after which to go on, or null for the beginning
   */
  public List<Due> due(UUID after) {
    return run(
        PracticeScope.NONE, connection -> ChangeRows.due(connection, clock.instant(), after, null));
  }

  /**
   * Ends one that nobody decided in time, or reminds of it once. Also of a suspended practice,
   * because others wait for it. It is safe to repeat.
   */
  public void act(Due due) {
    run(
        PracticeScope.of(due.practice()),
        connection -> {
          PracticeLock.hold(connection);
          var found = ChangeRows.withId(connection, due.id());
          var worker = new Caller.Worker(PracticeStates.current(connection));
          if (found.isEmpty()
              || gate.decide(worker, Action.END_OVERDUE_CHANGES) != Decision.ALLOWED) {
            return null;
          }
          Addresses.hold(connection, found.get().entry());
          // As in a decision.
          var now = clock.instant();
          var change = ChangeRows.withId(connection, due.id()).orElseThrow();
          if (change.isOver(now)) {
            end(connection, change, Stored.TIMED_OUT, now, Decider.NOBODY, Actor.JOB);
          } else if (change.isPending(now)
              && change.remindedAt() == null
              && !now.isBefore(change.remindAt())) {
            ChangeRows.noteReminded(connection, change.id(), now);
            emails.remind(
                connection,
                change,
                change.secondBy() == null && !Calls.onlySuperAdminConfirms(connection));
          }
          return null;
        });
  }

  /**
   * For the Super Admin: what waits in any practice, the oldest first.
   *
   * @param before the one after which to go on, or null for the oldest ones
   */
  public OfEveryPractice waitingOfEveryPractice(SignedIn superAdmin, UUID before) {
    return ofEveryPractice(superAdmin, true, before);
  }

  /**
   * For the Super Admin: every other one of every practice, the newest first.
   *
   * @param before the one after which to go on, or null for the newest ones
   */
  public OfEveryPractice endedOfEveryPractice(SignedIn superAdmin, UUID before) {
    return ofEveryPractice(superAdmin, false, before);
  }

  /** The lookup gives only IDs and numbers. Each practice is read in a transaction of its own. */
  private OfEveryPractice ofEveryPractice(SignedIn superAdmin, boolean waiting, UUID before) {
    var found =
        run(
            PracticeScope.PLATFORM,
            connection -> ChangeRows.ofEveryPractice(connection, waiting, before, MOST + 1));
    var wanted = found.stream().limit(MOST).toList();
    var changes = new HashMap<UUID, OfPractice>();
    wanted.stream()
        .collect(Collectors.groupingBy(Found::practice))
        .forEach((practice, ofPractice) ->
            read(superAdmin, practice, ofPractice)
                .forEach(one -> changes.put(one.change().id(), one)));
    return new OfEveryPractice(
        wanted.stream().map(one -> changes.get(one.id())).flatMap(Stream::ofNullable).toList(),
        found.size() > MOST);
  }

  private List<OfPractice> read(SignedIn superAdmin, UUID practice, List<Found> wanted) {
    var numbers = wanted.stream().collect(Collectors.toMap(Found::id, one -> one));
    return run(
        PracticeScope.of(practice),
        connection -> {
          var name = Identities.standing(connection).now().name();
          var rows = ChangeRows.withIds(connection, wanted.stream().map(Found::id).toList());
          var shown =
              ChangeRows.shown(
                  connection,
                  rows,
                  superAdmin.person(),
                  clock.instant(),
                  Calls.onlySuperAdminConfirms(connection));
          var all = new ArrayList<OfPractice>();
          for (var change : shown) {
            all.add(
                new OfPractice(
                    practice,
                    name,
                    change,
                    numbers.get(change.id()).requests(),
                    numbers.get(change.id()).practices(),
                    ChangeRows.isOfAnother(connection, change.entry().id(), change.newEmail())));
          }
          return all;
        });
  }

  /** What became of exactly this one, whatever the practice did besides. */
  private ChangeResult done(Connection connection, UUID change, UUID person, Instant now)
      throws SQLException {
    var row = ChangeRows.withId(connection, change).orElseThrow();
    var shown =
        ChangeRows.shown(
                connection, List.of(row), person, now, Calls.onlySuperAdminConfirms(connection))
            .getFirst();
    return new ChangeResult.Done(
        calls.overview(connection, shown.entry(), person).withChange(shown), shown);
  }

  private static Actor by(SignedIn who) {
    return Actor.person(who.person());
  }

  private void record(Connection connection, HistoryEvent event, Actor by, UUID entry)
      throws SQLException {
    history.record(connection, event, by, entry);
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, "The Directory", work);
  }
}
