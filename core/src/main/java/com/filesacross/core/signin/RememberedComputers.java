package com.filesacross.core.signin;

import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.RefusedException;
import com.filesacross.core.gate.Role;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import jakarta.enterprise.context.ApplicationScoped;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/**
 * Computers on which a person needs only the password. The browser holds "ID.secret", and the
 * secret changes with each use. So a secret that was used before shows that there are two copies,
 * and then that computer is forgotten.
 */
@ApplicationScoped
public class RememberedComputers {

  /**
   * @param token for the browser's cookie
   * @param endsAt fixed when the computer was remembered
   */
  public record Remembered(String token, Instant endsAt) {}

  /** What a token says about a person who signs in. */
  enum Fit {
    FITS,
    /** No token, or one of a computer that isn't remembered any more. */
    UNKNOWN,
    REPLACED,
    OTHER_PERSON
  }

  /** Why a computer is forgotten at a sign-in that was right. */
  private enum Choice {
    NOT_TICKED
  }

  /**
   * @param id null when it is unknown
   */
  record Found(Fit fit, UUID id, UUID person, Instant endsAt) {
    private static final Found NOTHING = new Found(Fit.UNKNOWN, null, null, null);
  }

  private final Transactions transactions;
  private final Sessions sessions;
  private final History history;
  private final Clock clock;

  public RememberedComputers(
      Transactions transactions, Sessions sessions, History history, Clock clock) {
    this.transactions = transactions;
    this.sessions = sessions;
    this.history = history;
    this.clock = clock;
  }

  /**
   * Whether the sign-in page can leave out the code. It says nothing about any account to somebody
   * without the token.
   *
   * @param token from the browser, or null
   */
  public boolean isRemembered(String token) {
    return token != null
        && transactions.run(
            scopeOf(token),
            connection -> {
              var found = find(connection, token, null, clock.instant());
              // Without a person to compare with, the right one is "other".
              return found.fit() == Fit.OTHER_PERSON
                  && RecoveryCodes.areComplete(connection, found.person());
            });
  }

  /** Whether any computer can be remembered now, whoever signs in. */
  public boolean isPossible() {
    return transactions.run(
        PracticeScope.NONE,
        connection ->
            !SettingValues.time(connection, Setting.REMEMBERED_COMPUTER).isZero()
                || !SettingValues.time(connection, Setting.REMEMBERED_COMPUTER_OF_SUPER_ADMIN)
                    .isZero());
  }

  private PracticeScope scopeOf(String token) {
    return transactions
        .run(PracticeScope.NONE, connection -> Lookups.rememberedComputer(connection, idOf(token)))
        .orElse(PracticeScope.NONE);
  }

  /**
   * Somebody tried to sign in on a computer that is remembered for a person of another practice.
   * That sign-in can't see it, so it is forgotten here. Each try runs the same statements, also
   * without such a computer.
   *
   * @param token from the browser, or null
   * @param signingIn the practice of the sign-in
   */
  void forgetElsewhere(String token, PracticeScope signingIn) {
    var scope = scopeOf(token);
    // The sign-in has judged one of its own practice already, and may have given it a new token.
    var unjudged = scope.equals(signingIn) ? null : token;
    transactions.run(
        scope,
        connection -> {
          forgetWhenWrong(connection, find(connection, unjudged, null, clock.instant()));
          return null;
        });
  }

  /** Every computer is forgotten, and every session ends except the one that asks. */
  public void forgetAll(PracticeScope scope, UUID person, String sessionToken) {
    transactions.run(
        scope,
        connection -> {
          Accounts.hold(connection, person);
          // It can have ended during the wait, also because the person was removed.
          if (!Sessions.isAt(connection, sessionToken, null, clock.instant())) {
            throw new RefusedException(Decision.NOT_SIGNED_IN);
          }
          var computers = deleteAll(connection, person);
          var ended = sessions.endOthers(connection, person, sessionToken);
          history.record(
              connection,
              HistoryEvent.ALL_COMPUTERS_FORGOTTEN,
              Actor.person(person),
              person,
              Detail.of(Detail.Name.COMPUTERS, computers),
              Detail.of(Detail.Name.SESSIONS, ended));
          return null;
        });
  }

  /**
   * @param person who signs in, or null when there is no such account
   */
  Found find(Connection connection, String token, UUID person, Instant now) throws SQLException {
    var id = idOf(token);
    try (var question =
        connection.prepareStatement(
            """
            SELECT person_id, token_hash, ends_at FROM core.remembered_computer
            WHERE id = ? AND ends_at > ?\
            """)) {
      question.setObject(1, id, java.sql.Types.OTHER);
      question.setObject(2, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return Found.NOTHING;
        }
        var owner = answer.getObject(1, UUID.class);
        var fit =
            !MessageDigest.isEqual(answer.getBytes(2), SecretToken.hash(token))
                ? Fit.REPLACED
                : owner.equals(person) ? Fit.FITS : Fit.OTHER_PERSON;
        return new Found(fit, id, owner, answer.getObject(3, OffsetDateTime.class).toInstant());
      }
    }
  }

  private static UUID idOf(String token) {
    var dot = token == null ? -1 : token.indexOf('.');
    try {
      return dot < 0 ? null : UUID.fromString(token.substring(0, dot));
    } catch (IllegalArgumentException _) {
      return null;
    }
  }

  /** Remembers this computer, or gives nothing when the setting says so. */
  Optional<Remembered> remember(Connection connection, UUID person, Role role, Instant now)
      throws SQLException {
    var length = SettingValues.time(connection, lengthFor(role));
    if (length.isZero()) {
      return Optional.empty();
    }
    var id = Ids.next(now);
    var remembered = new Remembered(tokenFor(id), now.plus(length));
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.remembered_computer (id, person_id, token_hash, made_at, ends_at)
            VALUES (?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, id);
      change.setObject(2, person);
      change.setBytes(3, SecretToken.hash(remembered.token()));
      change.setObject(4, now.atOffset(ZoneOffset.UTC));
      change.setObject(5, remembered.endsAt().atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
    history.record(
        connection,
        HistoryEvent.COMPUTER_REMEMBERED,
        Actor.person(person),
        person,
        Detail.of(Detail.Name.DAYS, length.toDays()));
    return Optional.of(remembered);
  }

  static Setting lengthFor(Role role) {
    return switch (role) {
      case SUPER_ADMIN -> Setting.REMEMBERED_COMPUTER_OF_SUPER_ADMIN;
      case PRACTICE_ADMIN, STAFF -> Setting.REMEMBERED_COMPUTER;
    };
  }

  /**
   * False when it was forgotten or used since it was found.
   *
   * @param token can be null
   */
  static boolean holdUnchanged(Connection connection, UUID id, String token) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM core.remembered_computer WHERE id = ? AND token_hash = ? FOR UPDATE")) {
      question.setObject(1, id);
      question.setBytes(2, SecretToken.hash(token == null ? "" : token));
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /** The next token of a computer that was used now. The end stays the same. */
  Remembered use(Connection connection, Found computer) throws SQLException {
    var token = tokenFor(computer.id());
    try (var change =
        connection.prepareStatement(
            "UPDATE core.remembered_computer SET token_hash = ? WHERE id = ?")) {
      change.setBytes(1, SecretToken.hash(token));
      change.setObject(2, computer.id());
      change.executeUpdate();
      return new Remembered(token, computer.endsAt());
    }
  }

  private static String tokenFor(UUID id) {
    return id + "." + SecretToken.next();
  }

  /** Forgets a computer whose token was used before, or belongs to somebody else. */
  void forgetWhenWrong(Connection connection, Found computer) throws SQLException {
    if ((computer.fit() == Fit.REPLACED || computer.fit() == Fit.OTHER_PERSON)
        && delete(connection, computer)) {
      recordForgotten(connection, Actor.VISITOR, computer, computer.fit());
    }
  }

  /** Its person signed in with a code, and didn't ask to remember it any longer. */
  void forgetUnticked(Connection connection, Found computer) throws SQLException {
    if (delete(connection, computer)) {
      recordForgotten(connection, Actor.person(computer.person()), computer, Choice.NOT_TICKED);
    }
  }

  private void recordForgotten(Connection connection, Actor actor, Found computer, Enum<?> reason)
      throws SQLException {
    history.record(
        connection,
        HistoryEvent.COMPUTER_FORGOTTEN,
        actor,
        computer.person(),
        Detail.of(Detail.Name.REASON, reason));
  }

  static boolean delete(Connection connection, Found computer) throws SQLException {
    try (var change =
        connection.prepareStatement("DELETE FROM core.remembered_computer WHERE id = ?")) {
      change.setObject(1, computer.id());
      return change.executeUpdate() == 1;
    }
  }

  static int deleteAll(Connection connection, UUID person) throws SQLException {
    try (var change =
        connection.prepareStatement("DELETE FROM core.remembered_computer WHERE person_id = ?")) {
      change.setObject(1, person);
      return change.executeUpdate();
    }
  }

  /** Of the practice of the transaction. */
  static int deleteAllOfPractice(Connection connection) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.remembered_computer WHERE practice_id = core.current_practice()")) {
      return change.executeUpdate();
    }
  }

  /** Skips what another sign-in holds, so that two never wait for each other. */
  static void deleteOld(Connection connection, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.remembered_computer WHERE id IN (
              SELECT id FROM core.remembered_computer WHERE ends_at <= ? FOR UPDATE SKIP LOCKED)\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }
}
