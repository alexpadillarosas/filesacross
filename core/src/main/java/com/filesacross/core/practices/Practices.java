package com.filesacross.core.practices;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.PracticeCheck;
import com.filesacross.core.gate.Product;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.CheckState;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.identity.Standing;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.core.signin.SuperAdminAccount;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * What can be seen and done about practices themselves. The gate has already said that this is
 * allowed.
 */
@ApplicationScoped
public class Practices {

  /** A check that counts now. */
  public record Recorded(PracticeCheck kind, String by, Instant at) {}

  /**
   * @param complete whether everything is filled in and the Reply Inbox is confirmed
   * @param changedSinceCheck whether it was checked, and has other details since
   * @param emailState of the email that said so, or null without one
   * @param suspendedSince null while it isn't suspended
   * @param newRequestsStoppedSince null while it may start new ones. Independent of the one before
   */
  public record Practice(
      UUID id,
      String name,
      Abn abn,
      List<Product> switchedOn,
      Instant createdAt,
      boolean complete,
      List<Recorded> checks,
      boolean changedSinceCheck,
      EmailState emailState,
      Instant suspendedSince,
      Instant newRequestsStoppedSince) {

    public CheckState check() {
      return CheckState.of(complete, checks.size());
    }
  }

  /** What its own people see. */
  public record OwnPractice(String name, Standing standing) {}

  /**
   * A form as it was typed. Each text can be null.
   *
   * @param form the same each time that this form is sent
   * @param shown the practices with the same ABN that the person was told about, and goes on
   */
  public record NewPractice(UUID form, String name, String abn, Set<UUID> shown) {}

  /** What the lookup found for a form. */
  private record Earlier(UUID practice, boolean sameForm) {}

  private final Transactions transactions;
  private final History history;
  private final Clock clock;

  public Practices(Transactions transactions, History history, Clock clock) {
    this.transactions = transactions;
    this.history = history;
    this.clock = clock;
  }

  /** All of them, by name. */
  public List<Practice> list() {
    return transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          var names = SuperAdminAccount.names(connection);
          try (var question =
                  connection.prepareStatement(
                      """
                      SELECT found_practice_id, found_name, found_abn, found_products,
                        found_created_at, is_complete, was_checked, found_kinds, found_checked_by,
                        found_checked_at, %s, suspended_since, stopped_since
                      FROM core.list_practices() JOIN core.list_practice_checks()
                        USING (found_practice_id)
                        LEFT JOIN (
                          SELECT found_practice_id,
                            max(found_started_at) FILTER (WHERE found_kind = 'SUSPENDED')
                              AS suspended_since,
                            max(found_started_at) FILTER (WHERE found_kind = 'NO_NEW_REQUESTS')
                              AS stopped_since
                          FROM core.list_practice_stops() WHERE found_ended_at IS NULL
                          GROUP BY 1) stops USING (found_practice_id)
                        CROSS JOIN LATERAL (SELECT found_email_state AS state,
                          found_email_try_failed AS try_failed, found_email_report AS report) e
                      ORDER BY lower(found_name), found_practice_id\
                      """
                          .formatted(EmailState.SQL));
              var answer = question.executeQuery()) {
            var practices = new ArrayList<Practice>();
            while (answer.next()) {
              var products = (String[]) answer.getArray(4).getArray();
              var checks = checksIn(answer, names);
              var changedSinceCheck =
                  answer.getBoolean(7) && checks.size() < PracticeCheck.values().length;
              var emailState = answer.getString(11);
              practices.add(
                  new Practice(
                      answer.getObject(1, UUID.class),
                      answer.getString(2),
                      new Abn(answer.getString(3)),
                      Arrays.stream(products).map(Product::valueOf).toList(),
                      answer.getObject(5, OffsetDateTime.class).toInstant(),
                      answer.getBoolean(6),
                      checks,
                      changedSinceCheck,
                      changedSinceCheck && emailState != null
                          ? EmailState.valueOf(emailState)
                          : null,
                      moment(answer.getObject(12, OffsetDateTime.class)),
                      moment(answer.getObject(13, OffsetDateTime.class))));
            }
            return practices;
          }
        });
  }

  private static Instant moment(OffsetDateTime stored) {
    return stored == null ? null : stored.toInstant();
  }

  /** The three lists have the same order. */
  private static List<Recorded> checksIn(ResultSet answer, Map<UUID, String> names)
      throws SQLException {
    var kinds = (String[]) answer.getArray(8).getArray();
    var people = (UUID[]) answer.getArray(9).getArray();
    var moments = (Timestamp[]) answer.getArray(10).getArray();
    var checks = new ArrayList<Recorded>();
    for (var index = 0; index < kinds.length; index++) {
      checks.add(
          new Recorded(
              PracticeCheck.valueOf(kinds[index]),
              names.get(people[index]),
              moments[index].toInstant()));
    }
    checks.sort(Comparator.comparing(Recorded::kind));
    return List.copyOf(checks);
  }

  /** For its own people. Another practice doesn't exist for them. */
  public Optional<OwnPractice> own(PracticeScope own, UUID practice) {
    return transactions.run(
        own,
        connection -> {
          try (var question =
              connection.prepareStatement("SELECT name FROM core.practice WHERE id = ?")) {
            question.setObject(1, practice);
            try (var answer = question.executeQuery()) {
              return answer.next()
                  ? Optional.of(
                      new OwnPractice(answer.getString(1), Identities.standing(connection)))
                  : Optional.empty();
            }
          }
        });
  }

  /** Creates one with record transfers switched on, unless something is wrong with the form. */
  public NewPracticeResult create(SignedIn superAdmin, NewPractice typed) {
    var name = TypedName.clean(typed.name());
    if (TypedName.isMissing(name)) {
      return new NewPracticeResult.NameMissing();
    }
    if (TypedName.isTooLong(name)) {
      return new NewPracticeResult.NameTooLong();
    }
    return switch (Abn.check(typed.abn())) {
      case AbnCheck.Fault fault -> new NewPracticeResult.AbnWrong(fault);
      case Abn abn -> create(superAdmin, typed, name, abn);
    };
  }

  private NewPracticeResult create(SignedIn superAdmin, NewPractice typed, String name, Abn abn) {
    // As exact as the database keeps it.
    var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    var made =
        new Practice(
            Ids.next(now),
            name,
            abn,
            List.of(Product.TRANSFERS),
            now,
            false,
            List.of(),
            false,
            null,
            null,
            null);
    // The new practice is made as one of its own, with an ID that nobody sent.
    var earlier =
        transactions.run(
            PracticeScope.of(made.id()),
            connection -> {
              onlyOneAtATime(connection);
              PracticeLock.check(connection, clock, superAdmin, Action.CREATE_PRACTICE);
              var found = find(connection, typed.form(), abn);
              if (mayCreate(found, typed.shown())) {
                insert(connection, typed.form(), made);
                history.record(
                    connection,
                    HistoryEvent.PRACTICE_CREATED,
                    Actor.person(superAdmin.person()),
                    made.id());
                return List.<Earlier>of();
              }
              return found;
            });
    return earlier.isEmpty() ? new NewPracticeResult.Created(made) : whyNot(earlier, name, abn);
  }

  /** Not when this form did it before, nor while the person doesn't know everyone with this ABN. */
  private static boolean mayCreate(List<Earlier> found, Set<UUID> shown) {
    return found.stream().allMatch(one -> !one.sameForm() && shown.contains(one.practice()));
  }

  /** The lookup gives only IDs. The names are in the list of the Super Admin. */
  private NewPracticeResult whyNot(List<Earlier> earlier, String name, Abn abn) {
    var ofThisForm = earlier.stream().filter(Earlier::sameForm).map(Earlier::practice).toList();
    var wanted =
        ofThisForm.isEmpty() ? earlier.stream().map(Earlier::practice).toList() : ofThisForm;
    var found = list().stream().filter(practice -> wanted.contains(practice.id())).toList();
    if (ofThisForm.isEmpty()) {
      return new NewPracticeResult.AbnInUse(found);
    }
    var practice = found.getFirst();
    return practice.name().equals(name) && practice.abn().equals(abn)
        ? new NewPracticeResult.Created(practice)
        : new NewPracticeResult.FormUsed(practice);
  }

  /** So that two forms at the same moment can't both miss the other one. */
  private static void onlyOneAtATime(Connection connection) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT pg_advisory_xact_lock(hashtext('filesacross new practice'))")) {
      question.execute();
    }
  }

  private static List<Earlier> find(Connection connection, UUID form, Abn abn) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT found_practice_id, same_form FROM core.find_practices(?, ?)")) {
      question.setObject(1, form);
      question.setString(2, abn.digits());
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<Earlier>();
        while (answer.next()) {
          found.add(new Earlier(answer.getObject(1, UUID.class), answer.getBoolean(2)));
        }
        return found;
      }
    }
  }

  private static void insert(Connection connection, UUID form, Practice practice)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.practice (id, form_id, name, given_name, abn, created_at)
            VALUES (?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, practice.id());
      change.setObject(2, form);
      change.setString(3, practice.name());
      change.setString(4, practice.name());
      change.setString(5, practice.abn().digits());
      change.setObject(6, practice.createdAt().atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
    try (var change =
        connection.prepareStatement(
            "INSERT INTO core.practice_product (product, switched_on) VALUES (?, true)")) {
      for (var product : practice.switchedOn()) {
        change.setString(1, product.name());
        change.executeUpdate();
      }
    }
  }
}
