package com.filesacross.core.signin;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.Tries.Scope;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * What the private command does with the one Super Admin account. It isn't part of the running
 * server, whose database role can neither add a person nor make a set-up link.
 */
public class SuperAdminAccount {

  public enum State {
    NONE,
    /** Created, but its set-up was never finished. */
    WAITING,
    FINISHED
  }

  /**
   * @param token for the link, shown once
   */
  public record NewLink(String token, Duration length) {}

  private final Transactions transactions;
  private final Gate gate;
  private final History history;
  private final Clock clock;

  public SuperAdminAccount(Transactions transactions, Gate gate, History history, Clock clock) {
    this.transactions = transactions;
    this.gate = gate;
    this.history = history;
    this.clock = clock;
  }

  public State state() {
    return transactions.run(PracticeScope.PLATFORM, SuperAdminAccount::stateOf);
  }

  private static State stateOf(Connection connection) throws SQLException {
    return Accounts.superAdmin(connection)
        .map(account -> account.finished() ? State.FINISHED : State.WAITING)
        .orElse(State.NONE);
  }

  /** Where the platform writes to the Super Admin. Nothing when there is none yet. */
  public static Optional<String> emailAddress(Connection connection) throws SQLException {
    return Accounts.superAdmin(connection).map(Accounts.SuperAdmin::email);
  }

  /** Who recorded something for the platform, by ID. The address stands for a missing name. */
  public static Map<UUID, String> names(Connection connection) throws SQLException {
    try (var question =
            connection.prepareStatement(
                "SELECT id, coalesce(name, email) FROM core.person WHERE role = 'SUPER_ADMIN'");
        var answer = question.executeQuery()) {
      var names = new HashMap<UUID, String>();
      while (answer.next()) {
        names.put(answer.getObject(1, UUID.class), answer.getString(2));
      }
      return names;
    }
  }

  /** Creates the account, or gives one that is still waiting another address and a new link. */
  public NewLink create(Caller caller, EmailAddress email) {
    check(caller, Action.CREATE_SUPER_ADMIN);
    return transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          onlyOneAtATime(connection);
          var now = clock.instant();
          var account = Accounts.superAdmin(connection);
          if (account.isPresent() && account.get().finished()) {
            throw new IllegalStateException("The Super Admin is already set up");
          }
          UUID person;
          if (account.isPresent()) {
            person = account.get().id();
            // The link first, as when a set-up finishes, so that they never wait for each other.
            deleteLinks(connection, person);
            var waiting =
                update(
                    connection,
                    "UPDATE core.person SET email = ? WHERE id = ? AND set_up_at IS NULL",
                    email.value(),
                    person);
            if (waiting == 0) {
              throw new IllegalStateException("The Super Admin was set up at this moment");
            }
            if (!email.value().equals(account.get().email())) {
              history.record(connection, HistoryEvent.EMAIL_CHANGED, Actor.SERVER_COMMAND, person);
            }
          } else {
            person = Ids.next(now);
            update(
                connection,
                """
                INSERT INTO core.person (id, email, role, created_at)
                VALUES (?, ?, 'SUPER_ADMIN', ?)\
                """,
                person,
                email.value(),
                now.atOffset(ZoneOffset.UTC));
            history.record(connection, HistoryEvent.ACCOUNT_CREATED, Actor.SERVER_COMMAND, person);
          }
          return newLink(connection, person, now);
        });
  }

  /**
   * Ends the password, authenticator app, recovery codes, remembered computers, sessions and lock
   * at once, and gives a new link.
   */
  public NewLink reset(Caller caller) {
    check(caller, Action.RESET_SUPER_ADMIN);
    return transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          onlyOneAtATime(connection);
          var account =
              Accounts.superAdmin(connection)
                  .orElseThrow(() -> new IllegalStateException("There is no Super Admin yet"));
          var person = account.id();
          // In the same order as signing in and setting up, so that they never wait for each other.
          Tries.forget(connection, Scope.ACCOUNT, Tries.keyOf(account.email()));
          deleteLinks(connection, person);
          update(
              connection,
              """
              UPDATE core.person SET password_hash = NULL, authenticator_secret = NULL,
                authenticator_last_step = NULL, set_up_at = NULL
              WHERE id = ?\
              """,
              person);
          RememberedComputers.deleteAll(connection, person);
          update(connection, "DELETE FROM core.recovery_code WHERE person_id = ?", person);
          update(connection, "DELETE FROM core.session WHERE person_id = ?", person);
          history.record(connection, HistoryEvent.SIGN_IN_RESET, Actor.SERVER_COMMAND, person);
          return newLink(connection, person, clock.instant());
        });
  }

  private void check(Caller caller, Action action) {
    if (gate.decide(caller, action) != Decision.ALLOWED) {
      throw new IllegalStateException(action + " is not allowed");
    }
  }

  /** Two commands at the same moment must not both see "no account". */
  private static void onlyOneAtATime(Connection connection) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT pg_advisory_xact_lock(hashtext('filesacross super admin account'))")) {
      question.execute();
    }
  }

  private NewLink newLink(Connection connection, UUID person, Instant now) throws SQLException {
    deleteLinks(connection, person);
    var token = SecretToken.next();
    var length = SettingValues.time(connection, Setting.SET_UP_LINK);
    update(
        connection,
        """
        INSERT INTO core.set_up_link (id, person_id, token_hash, made_at, expires_at)
        VALUES (?, ?, ?, ?, ?)\
        """,
        Ids.next(now),
        person,
        SecretToken.hash(token),
        now.atOffset(ZoneOffset.UTC),
        now.plus(length).atOffset(ZoneOffset.UTC));
    history.record(connection, HistoryEvent.SET_UP_LINK_MADE, Actor.SERVER_COMMAND, person);
    return new NewLink(token, length);
  }

  private static void deleteLinks(Connection connection, UUID person) throws SQLException {
    update(connection, "DELETE FROM core.set_up_link WHERE person_id = ?", person);
  }

  private static int update(Connection connection, String sql, Object... values)
      throws SQLException {
    try (var change = connection.prepareStatement(sql)) {
      for (var index = 0; index < values.length; index++) {
        change.setObject(index + 1, values[index]);
      }
      return change.executeUpdate();
    }
  }
}
