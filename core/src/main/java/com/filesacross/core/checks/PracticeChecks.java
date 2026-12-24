package com.filesacross.core.checks;

import com.filesacross.core.checks.CheckRows.Row;
import com.filesacross.core.checks.ChecksOverview.PracticeAdmin;
import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.PracticeDetails;
import com.filesacross.core.details.PracticeOverview;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.PracticeCheck;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.Detail.OfCheck;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identity;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.practices.PhoneNumber;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.core.signin.SuperAdminAccount;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The three checks that a practice is genuine (FR-1), as the Super Admin records them. The gate has
 * already said that this is allowed. People do the checks: nothing here looks anything up.
 */
@ApplicationScoped
public class PracticeChecks {

  /**
   * What the page showed, so that nobody records a check of details, or overwrites one, that they
   * didn't see.
   *
   * @param version of the details that the check belongs to
   * @param timesRecorded of this check, or 0 when there was none
   */
  public record Seen(int version, int timesRecorded) {}

  /**
   * A call as it was typed.
   *
   * @param number the one that was called
   * @param practiceAdmin who was confirmed, or null
   */
  public record Call(
      String number,
      UUID practiceAdmin,
      boolean practiceAdminConfirmed,
      boolean replyInboxConfirmed) {}

  /** What a check found. Two of the three are null. */
  private record Found(String registerName, String listing, PracticeAdmin practiceAdmin) {
    static final Found NOTHING = new Found(null, null, null);

    static Found of(Row row) {
      return new Found(row.registerName(), row.listing(), row.practiceAdmin());
    }

    String practiceAdminId() {
      return practiceAdmin == null ? null : practiceAdmin.id().toString();
    }
  }

  /** Compares what was typed with the details as they are now, and adds everything wrong. */
  private interface Comparison {
    Found compare(Connection connection, Identity now, List<WrongCheck> wrong) throws SQLException;
  }

  private final Transactions transactions;
  private final PracticeDetails details;
  private final History history;
  private final Clock clock;

  public PracticeChecks(
      Transactions transactions, PracticeDetails details, History history, Clock clock) {
    this.transactions = transactions;
    this.details = details;
    this.history = history;
    this.clock = clock;
  }

  /** Nothing when there is no such practice. */
  public Optional<ChecksOverview> find(UUID practice) {
    var names = names();
    return scopeOf(practice)
        .flatMap(scope ->
            transactions.run(
                scope,
                connection -> {
                  var found = details.read(connection, practice);
                  return found.isEmpty()
                      ? Optional.empty()
                      : Optional.of(overview(connection, found.get(), names));
                }));
  }

  /** The register shows the ABN as active, and for this practice. */
  public CheckResult recordAbn(
      SignedIn superAdmin, UUID practice, Seen seen, String typedName, boolean confirmed) {
    var name = TypedName.clean(typedName);
    return record(
        superAdmin,
        practice,
        PracticeCheck.ABN,
        seen,
        (connection, now, wrong) -> {
          addWhen(TypedName.isMissing(name), wrong, WrongCheck.REGISTER_NAME_MISSING);
          addWhen(TypedName.isTooLong(name), wrong, WrongCheck.REGISTER_NAME_TOO_LONG);
          addWhen(!confirmed, wrong, WrongCheck.ABN_NOT_CONFIRMED);
          return new Found(name, null, null);
        });
  }

  /** A public page shows the practice with the same name and phone number. */
  public CheckResult recordListing(
      SignedIn superAdmin, UUID practice, Seen seen, String typedAddress, boolean confirmed) {
    var address = ListingAddress.of(typedAddress);
    return record(
        superAdmin,
        practice,
        PracticeCheck.LISTING,
        seen,
        (connection, now, wrong) -> {
          addWhen(address.isEmpty(), wrong, WrongCheck.LISTING_WRONG);
          addWhen(!confirmed, wrong, WrongCheck.LISTING_NOT_CONFIRMED);
          return new Found(null, address.map(ListingAddress::value).orElse(null), null);
        });
  }

  /** Somebody at the listed number confirmed the Practice Admin and the Reply Inbox. */
  public CheckResult recordCall(SignedIn superAdmin, UUID practice, Seen seen, Call call) {
    var number = PhoneNumber.of(call.number()).map(PhoneNumber::digits);
    return record(
        superAdmin,
        practice,
        PracticeCheck.CALL,
        seen,
        (connection, now, wrong) -> {
          addWhen(number.isEmpty(), wrong, WrongCheck.NUMBER_WRONG);
          addWhen(
              number.isPresent() && now.phone() != null && !number.get().equals(now.phone()),
              wrong,
              WrongCheck.NUMBER_DIFFERENT);
          var practiceAdmin =
              CheckRows.practiceAdmins(connection).stream()
                  .filter(person -> person.id().equals(call.practiceAdmin()))
                  .findFirst();
          addWhen(practiceAdmin.isEmpty(), wrong, WrongCheck.PRACTICE_ADMIN_MISSING);
          addWhen(!call.practiceAdminConfirmed(), wrong, WrongCheck.PRACTICE_ADMIN_NOT_CONFIRMED);
          addWhen(!call.replyInboxConfirmed(), wrong, WrongCheck.REPLY_INBOX_NOT_CONFIRMED);
          return new Found(null, null, practiceAdmin.orElse(null));
        });
  }

  private static void addWhen(boolean isWrong, List<WrongCheck> wrong, WrongCheck field) {
    if (isWrong) {
      wrong.add(field);
    }
  }

  private CheckResult record(
      SignedIn superAdmin, UUID practice, PracticeCheck kind, Seen seen, Comparison comparison) {
    var scope = scopeOf(practice);
    if (scope.isEmpty()) {
      return new CheckResult.NotFound();
    }
    var names = names();
    return transactions.run(
        scope.get(),
        connection -> {
          PracticeLock.hold(connection, clock, superAdmin, Action.RECORD_PRACTICE_CHECK);
          var before = details.read(connection, practice);
          if (before.isEmpty()) {
            return new CheckResult.NotFound();
          }
          var standing = before.get().standing();
          if (standing.version() != seen.version()) {
            return new CheckResult.ChangedMeanwhile();
          }
          var wrong = new ArrayList<WrongCheck>();
          var found = comparison.compare(connection, standing.now(), wrong);
          if (!wrong.isEmpty()) {
            return new CheckResult.Wrong(List.copyOf(wrong));
          }
          var checks = CheckRows.current(connection);
          var earlier = checks.stream().filter(check -> check.kind() == kind).findFirst();
          int timesRecorded = earlier.map(Row::timesRecorded).orElse(0);
          if (seen.timesRecorded() < timesRecorded
              && earlier.map(Found::of).filter(found::equals).isPresent()) {
            // Recorded already, by a try whose answer was lost or in another window.
            return new CheckResult.Done(overview(connection, before.get(), names));
          }
          // One that is there can be corrected, because the details that it belongs to are there
          // too.
          if (earlier.isEmpty() && !before.get().missing().isEmpty()) {
            return new CheckResult.NotReady();
          }
          if (timesRecorded != seen.timesRecorded()) {
            return new CheckResult.RecordedMeanwhile();
          }
          var now = clock.instant();
          var identity = checks.isEmpty() ? Ids.next(now) : checks.getFirst().identity();
          if (checks.isEmpty()) {
            CheckRows.addIdentity(connection, identity, standing);
          }
          CheckRows.store(
              connection,
              new Row(
                  identity,
                  kind,
                  superAdmin.person(),
                  now,
                  timesRecorded + 1,
                  found.registerName(),
                  found.listing(),
                  found.practiceAdmin()));
          history.record(
              connection,
              HistoryEvent.PRACTICE_CHECK_RECORDED,
              Actor.person(superAdmin.person()),
              practice,
              Detail.of(Detail.Name.CHECK, kind),
              change(kind, earlier.map(Found::of).orElse(Found.NOTHING), found));
          var after = details.read(connection, practice).orElseThrow();
          if (after.standing().isChecked() && !standing.isChecked()) {
            history.record(
                connection,
                HistoryEvent.PRACTICE_CHECKED,
                Actor.person(superAdmin.person()),
                practice);
            if (standing.lastChecked() != null) {
              Outbox.remove(connection, Subject.checkedDetails(standing.lastChecked().id()));
            }
          }
          return new CheckResult.Done(overview(connection, after, names));
        });
  }

  private static Detail change(PracticeCheck kind, Found before, Found after) {
    return switch (kind) {
      case ABN ->
          Detail.changed(OfCheck.REGISTER_NAME, before.registerName(), after.registerName());
      case LISTING -> Detail.changed(OfCheck.LISTING, before.listing(), after.listing());
      case CALL ->
          Detail.changed(OfCheck.PRACTICE_ADMIN, before.practiceAdminId(), after.practiceAdminId());
    };
  }

  private static ChecksOverview overview(
      Connection connection, PracticeOverview practice, Map<UUID, String> names)
      throws SQLException {
    var last = practice.standing().lastChecked();
    return new ChecksOverview(
        practice,
        CheckRows.current(connection).stream()
            .map(check -> check.shown(names.get(check.by())))
            .toList(),
        CheckRows.practiceAdmins(connection),
        practice.standing().isStopped() ? CheckRows.emailState(connection, last.id()) : null);
  }

  /** In a transaction of its own, because no practice can see the Super Admin. */
  private Map<UUID, String> names() {
    return transactions.run(PracticeScope.PLATFORM, SuperAdminAccount::names);
  }

  private Optional<PracticeScope> scopeOf(UUID practice) {
    return transactions.run(
        PracticeScope.NONE, connection -> Lookups.practice(connection, practice));
  }
}
