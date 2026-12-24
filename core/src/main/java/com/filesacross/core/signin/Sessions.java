package com.filesacross.core.signin;

import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Role;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/** Sessions are rows in the database, so ending one works on the next request (AD-13). */
@ApplicationScoped
public class Sessions {

  private final Transactions transactions;
  private final History history;
  private final Clock clock;

  public Sessions(Transactions transactions, History history, Clock clock) {
    this.transactions = transactions;
    this.history = history;
    this.clock = clock;
  }

  /**
   * Who is signed in with a token.
   *
   * @param token from the browser, or null
   */
  public Optional<Caller.Person> find(String token) {
    if (token == null) {
      return Optional.empty();
    }
    return transactions.run(connection -> {
      try (var question =
          connection.prepareStatement(
              """
              SELECT p.id, p.role FROM core.session s JOIN core.person p ON p.id = s.person_id
              WHERE s.token_hash = ? AND s.expires_at > ?\
              """)) {
        question.setBytes(1, SecretToken.hash(token));
        question.setObject(2, clock.instant().atOffset(ZoneOffset.UTC));
        try (var answer = question.executeQuery()) {
          return answer.next()
              ? Optional.of(
                  new Caller.Person(
                      answer.getObject(1, UUID.class), Role.valueOf(answer.getString(2))))
              : Optional.empty();
        }
      }
    });
  }

  /** Signs out. Nothing happens when the session has ended already. */
  public void end(String token) {
    transactions.run(connection -> {
      end(connection, token);
      return null;
    });
  }

  void end(Connection connection, String token) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.session WHERE token_hash = ? RETURNING person_id")) {
      change.setBytes(1, SecretToken.hash(token));
      try (var answer = change.executeQuery()) {
        if (answer.next()) {
          var person = answer.getObject(1, UUID.class);
          history.record(connection, HistoryEvent.SIGNED_OUT, Actor.person(person), person);
        }
      }
    }
  }

  /** Starts a session and gives its token, which is never shown again. */
  String start(Connection connection, UUID person, Instant now) throws SQLException {
    deleteOld(connection, now);
    var token = SecretToken.next();
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.session (id, token_hash, person_id, started_at, expires_at)
            VALUES (?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, Ids.next(now));
      change.setBytes(2, SecretToken.hash(token));
      change.setObject(3, person);
      change.setObject(4, now.atOffset(ZoneOffset.UTC));
      change.setObject(
          5,
          now.plus(SettingValues.time(connection, Setting.SESSION_LENGTH))
              .atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
    return token;
  }

  private static void deleteOld(Connection connection, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement("DELETE FROM core.session WHERE expires_at <= ?")) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }
}
