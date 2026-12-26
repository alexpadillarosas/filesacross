package com.filesacross.core.signin;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Caller.Step;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * One-time codes for somebody who lost the authenticator app. They are shown once, and only their
 * hashes are stored. A new set works only when the person says that it is saved. When that never
 * happens, the next sign-in shows other ones.
 */
@ApplicationScoped
public class RecoveryCodes {

  /** 120 bits, so that a fast hash is enough (NIST SP 800-63B asks for at least 112). */
  private static final int BYTES = 15;

  private static final int LONGEST_TYPED = 100;

  /**
   * A set that was just made.
   *
   * @param codes shown once
   * @param email whose codes they are
   */
  public record NewSet(UUID id, List<String> codes, String email, Instant madeAt) {}

  public enum Saved {
    SAVED,
    /** Another set was made since, so these codes will never work. */
    REPLACED,
    SESSION_ENDED
  }

  /**
   * @param token of the session that replaces the unfinished one, or null when it stays the same
   */
  public record SavedAnswer(Saved result, String token) {}

  private final Transactions transactions;
  private final Sessions sessions;
  private final History history;
  private final Clock clock;

  public RecoveryCodes(Transactions transactions, Sessions sessions, History history, Clock clock) {
    this.transactions = transactions;
    this.sessions = sessions;
    this.history = history;
    this.clock = clock;
  }

  /**
   * For somebody who has just proved the password and the authenticator app. Any earlier set works
   * until this one is saved. Nothing when the session has ended.
   */
  public Optional<NewSet> makeFirst(PracticeScope scope, UUID person, String sessionToken) {
    return transactions.run(
        scope,
        connection -> {
          Accounts.hold(connection, person);
          var now = clock.instant();
          return Sessions.isAt(connection, sessionToken, Step.SAVE_CODES, now)
              ? Optional.of(make(connection, person, now))
              : Optional.empty();
        });
  }

  /** For somebody who is signed in. Every earlier set stops working at once. */
  NewSet makeInstead(Connection connection, UUID person, Instant now) throws SQLException {
    Accounts.hold(connection, person);
    deleteAll(connection, person);
    return make(connection, person, now);
  }

  static void deleteAll(Connection connection, UUID person) throws SQLException {
    try (var change =
        connection.prepareStatement("DELETE FROM core.recovery_code WHERE person_id = ?")) {
      change.setObject(1, person);
      change.executeUpdate();
    }
  }

  /**
   * The person has saved a set. Safe to repeat for somebody who is signed in. During a sign-in the
   * session goes on with another token, so the old one can't repeat it.
   *
   * @param unfinished whether the session waits for this step
   */
  public SavedAnswer confirm(
      PracticeScope scope, UUID person, UUID set, String sessionToken, boolean unfinished) {
    return transactions.run(
        scope,
        connection -> {
          Accounts.hold(connection, person);
          // Read after the wait, in which the session can have ended.
          var now = clock.instant();
          var step = unfinished ? Step.SAVE_CODES : null;
          if (!Sessions.isAt(connection, sessionToken, step, now)) {
            return new SavedAnswer(Saved.SESSION_ENDED, null);
          }
          if (!isUnused(connection, person, set)) {
            return new SavedAnswer(Saved.REPLACED, null);
          }
          String token = null;
          if (unfinished) {
            var next = sessions.goOn(connection, sessionToken, step, null, now);
            if (next.isEmpty()) {
              return new SavedAnswer(Saved.SESSION_ENDED, null);
            }
            token = next.get();
          }
          if (save(connection, person, set, now)) {
            history.record(
                connection, HistoryEvent.RECOVERY_CODES_SAVED, Actor.person(person), person);
          }
          return new SavedAnswer(Saved.SAVED, token);
        });
  }

  /** The person is held. Replaces only codes that nobody has saved. */
  private NewSet make(Connection connection, UUID person, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.recovery_code WHERE person_id = ? AND saved_at IS NULL")) {
      change.setObject(1, person);
      change.executeUpdate();
    }
    var set = Ids.next(now);
    var codes = new ArrayList<String>();
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.recovery_code (person_id, code_hash, set_id, made_at)
            VALUES (?, ?, ?, ?)\
            """)) {
      for (var left = SettingValues.count(connection, Setting.RECOVERY_CODES); left > 0; left--) {
        var code = Base32.encode(SecretToken.randomBytes(BYTES));
        change.setObject(1, person);
        change.setBytes(2, hash(code));
        change.setObject(3, set);
        change.setObject(4, now.atOffset(ZoneOffset.UTC));
        change.addBatch();
        codes.add(String.join("-", code.split("(?<=\\G.{4})")));
      }
      change.executeBatch();
    }
    history.record(connection, HistoryEvent.RECOVERY_CODES_MADE, Actor.person(person), person);
    return new NewSet(set, List.copyOf(codes), Accounts.emailOf(connection, person), now);
  }

  /** Whether a set is there, saved or not, and none of its codes was used. */
  private static boolean isUnused(Connection connection, UUID person, UUID set)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT count(*) > 0 AND count(used_at) = 0 FROM core.recovery_code
            WHERE person_id = ? AND set_id = ?\
            """)) {
      question.setObject(1, person);
      question.setObject(2, set);
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getBoolean(1);
      }
    }
  }

  /** False when it was saved before. */
  private static boolean save(Connection connection, UUID person, UUID set, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.recovery_code SET saved_at = ?
            WHERE person_id = ? AND set_id = ? AND saved_at IS NULL\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, person);
      change.setObject(3, set);
      if (change.executeUpdate() == 0) {
        return false;
      }
    }
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.recovery_code WHERE person_id = ? AND set_id <> ?")) {
      change.setObject(1, person);
      change.setObject(2, set);
      change.executeUpdate();
    }
    return true;
  }

  /** Whether a person has a saved set of which no code was used. Otherwise a new set is due. */
  static boolean areComplete(Connection connection, UUID person) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT count(*) > 0 AND count(used_at) = 0 FROM core.recovery_code
            WHERE person_id = ? AND saved_at IS NOT NULL\
            """)) {
      question.setObject(1, person);
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getBoolean(1);
      }
    }
  }

  /** True once for each code of the saved set. */
  static boolean use(Connection connection, UUID person, String typed, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.recovery_code SET used_at = ?
            WHERE person_id = ? AND code_hash = ? AND saved_at IS NOT NULL AND used_at IS NULL\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, person);
      change.setBytes(3, hash(typed));
      return change.executeUpdate() == 1;
    }
  }

  /**
   * Without spaces and dashes of any kind, which programs put in when they show or copy a code. The
   * letters O, I and B can be read as digits, which no code has.
   */
  private static byte[] hash(String typed) {
    var code =
        typed.length() > LONGEST_TYPED
            ? ""
            : typed
                .replaceAll("[\\s\\p{Z}\\p{Cf}\\p{Pd}\\u2212]", "")
                .toUpperCase(Locale.ROOT)
                .replace('0', 'O')
                .replace('1', 'I')
                .replace('8', 'B');
    return SecretToken.hash(code);
  }
}
