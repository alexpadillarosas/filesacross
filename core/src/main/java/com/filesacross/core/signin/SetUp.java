package com.filesacross.core.signin;

import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.encryption.SecretBox;
import com.filesacross.core.gate.Caller.Step;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.signin.Tries.Scope;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/**
 * Finishes an account with a password and an authenticator app: the one that the private command
 * created or reset, the one of an invited person, who only then becomes a person of the practice,
 * or the one of a person who was reset.
 */
@ApplicationScoped
public class SetUp {

  public enum Result {
    FINISHED,
    /** Used, out of date, replaced or invented. The person never hears which. */
    LINK_REFUSED,
    PASSWORD_TOO_SHORT,
    PASSWORD_TOO_LONG,
    WRONG_CODE
  }

  /**
   * What the person needs to go on.
   *
   * @param key the new secret, as authenticator apps take it, or null for a link for passkeys
   * @param browserToken that only this browser gets, for {@link Passkeys.WithLink}, or null
   */
  public record Opened(String email, String key, String browserToken) {}

  /**
   * @param token of the new session, when the set-up is finished. It still misses the recovery
   *     codes
   */
  public record Answer(Result result, String token) {
    private Answer(Result result) {
      this(result, null);
    }
  }

  /**
   * A link that works now.
   *
   * @param person also of somebody invited, whose ID is the one of the invitation
   * @param passkeys whether it sets up passkeys, and never a password
   * @param closedSecret null until somebody opens it
   */
  private record Link(
      PracticeScope scope,
      UUID id,
      UUID person,
      String email,
      boolean invited,
      boolean passkeys,
      byte[] closedSecret) {}

  /** Undoes everything, so that the link still works when the Super Admin has corrected this. */
  private static class AddressTakenException extends RuntimeException {
    private static final long serialVersionUID = 1L;
  }

  private final Transactions transactions;
  private final SecretBox secretBox;
  private final Passwords passwords;
  private final Sessions sessions;
  private final Passkeys passkeys;
  private final History history;
  private final Clock clock;

  public SetUp(
      Transactions transactions,
      SecretBox secretBox,
      Passwords passwords,
      Sessions sessions,
      Passkeys passkeys,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.secretBox = secretBox;
    this.passwords = passwords;
    this.sessions = sessions;
    this.passkeys = passkeys;
    this.history = history;
    this.clock = clock;
  }

  /**
   * Makes a new authenticator secret each time, so whoever saw an earlier one can't use it. For
   * passkeys, it starts from the beginning each time.
   *
   * @param token from the link, or null
   */
  public Optional<Opened> open(String token) {
    var link = find(token);
    if (link.isEmpty()) {
      return Optional.empty();
    }
    if (link.get().passkeys()) {
      return passkeys
          .open(link.get().id(), link.get().person())
          .map(browser -> new Opened(link.get().email(), null, browser));
    }
    var secret = SecretToken.randomBytes(AuthenticatorCodes.SECRET_BYTES);
    var closed = secretBox.close(secret, link.get().person());
    var kept =
        transactions.run(
            link.get().scope(),
            connection -> keepSecret(connection, link.get(), closed, clock.instant()));
    return kept
        ? Optional.of(new Opened(link.get().email(), Base32.encode(secret), null))
        : Optional.empty();
  }

  /** Each text can be null. Nothing changes unless everything is right. */
  public Answer finish(String token, String password, String code) {
    var link = find(token);
    if (link.isEmpty() || link.get().passkeys() || link.get().closedSecret() == null) {
      return new Answer(Result.LINK_REFUSED);
    }
    if (password == null || !Passwords.isTooLong(password) && Passwords.isTooShort(password)) {
      return new Answer(Result.PASSWORD_TOO_SHORT);
    }
    if (Passwords.isTooLong(password)) {
      return new Answer(Result.PASSWORD_TOO_LONG);
    }
    var secret = secretBox.open(link.get().closedSecret(), link.get().person());
    var step = AuthenticatorCodes.stepOf(code, secret, clock.instant());
    if (step.isEmpty()) {
      return new Answer(Result.WRONG_CODE);
    }
    var hash = passwords.hash(password);
    try {
      return finish(link.get(), hash, step.getAsLong());
    } catch (AddressTakenException e) {
      return new Answer(Result.LINK_REFUSED);
    }
  }

  private Answer finish(Link link, String hash, long step) {
    return transactions.run(
        link.scope(),
        connection -> {
          var now = clock.instant();
          // Tries, link, invitation, email, person: in the same order as a reset, so that they
          // never wait for each other.
          var key = Tries.keyOf(link.email());
          Tries.hold(connection, Scope.ACCOUNT, key, now);
          if (!useUp(connection, link, now)) {
            return new Answer(Result.LINK_REFUSED);
          }
          var person = link.person();
          if (link.invited()) {
            if (!Accounts.join(connection, person, now)) {
              throw new AddressTakenException();
            }
            Outbox.remove(connection, Outbox.Subject.invitation(person));
            history.record(
                connection, HistoryEvent.INVITATION_ACCEPTED, Actor.person(person), person);
          } else {
            Outbox.remove(connection, Outbox.Subject.signInReset(person));
          }
          Accounts.finish(connection, person, hash, link.closedSecret(), step, now);
          // Wrong tries from before the account could be used must not lock it now.
          Tries.forget(connection, Scope.ACCOUNT, key);
          history.record(connection, HistoryEvent.SET_UP_FINISHED, Actor.person(person), person);
          return new Answer(
              Result.FINISHED, sessions.start(connection, person, Step.SAVE_CODES, now));
        });
  }

  private Optional<Link> find(String token) {
    if (token == null) {
      return Optional.empty();
    }
    var scope =
        transactions
            .run(
                PracticeScope.NONE,
                connection -> Lookups.setUpLink(connection, SecretToken.hash(token)))
            .orElse(PracticeScope.NONE);
    return transactions.run(
        scope,
        connection -> {
          try (var question =
              connection.prepareStatement(
                  """
                  SELECT l.id, coalesce(p.id, i.id), coalesce(p.email, i.email), i.id IS NOT NULL,
                    l.passkeys, l.authenticator_secret
                  FROM core.set_up_link l LEFT JOIN core.person p ON p.id = l.person_id
                    LEFT JOIN core.invitation i ON i.id = l.invitation_id
                  WHERE l.token_hash = ? AND l.used_at IS NULL AND l.expires_at > ?\
                  """)) {
            question.setBytes(1, SecretToken.hash(token));
            question.setObject(2, clock.instant().atOffset(ZoneOffset.UTC));
            try (var answer = question.executeQuery()) {
              return answer.next()
                  ? Optional.of(
                      new Link(
                          scope,
                          answer.getObject(1, UUID.class),
                          answer.getObject(2, UUID.class),
                          answer.getString(3),
                          answer.getBoolean(4),
                          answer.getBoolean(5),
                          answer.getBytes(6)))
                  : Optional.empty();
            }
          }
        });
  }

  private static boolean keepSecret(Connection connection, Link link, byte[] closed, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.set_up_link SET authenticator_secret = ?
            WHERE id = ? AND used_at IS NULL AND expires_at > ?\
            """)) {
      change.setBytes(1, closed);
      change.setObject(2, link.id());
      change.setObject(3, now.atOffset(ZoneOffset.UTC));
      return change.executeUpdate() == 1;
    }
  }

  /** Works once, and only while the link still holds the secret that the code was checked with. */
  private static boolean useUp(Connection connection, Link link, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.set_up_link SET used_at = ?, authenticator_secret = NULL
            WHERE id = ? AND used_at IS NULL AND expires_at > ? AND authenticator_secret = ?
              AND NOT passkeys\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, link.id());
      change.setObject(3, now.atOffset(ZoneOffset.UTC));
      change.setBytes(4, link.closedSecret());
      return change.executeUpdate() == 1;
    }
  }
}
