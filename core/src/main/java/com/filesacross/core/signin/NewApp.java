package com.filesacross.core.signin;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.encryption.SecretBox;
import com.filesacross.core.gate.Caller.Step;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

/** Connects a new authenticator app, after a recovery code stopped the old one. */
@ApplicationScoped
public class NewApp {

  public enum Result {
    CONNECTED,
    WRONG_CODE,
    /** In another window, while the code was checked. */
    KEY_REPLACED,
    SESSION_ENDED
  }

  /**
   * What the authenticator app needs.
   *
   * @param key the new secret, as such apps take it
   */
  public record Opened(String email, String key) {}

  /**
   * @param token of the session that replaces this one, when the app is connected
   */
  public record Answer(Result result, String token) {}

  private final Transactions transactions;
  private final SecretBox secretBox;
  private final Sessions sessions;
  private final History history;
  private final Clock clock;

  public NewApp(
      Transactions transactions,
      SecretBox secretBox,
      Sessions sessions,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.secretBox = secretBox;
    this.sessions = sessions;
    this.history = history;
    this.clock = clock;
  }

  /** Makes a new key each time, and only the last one works. Nothing when the session has ended. */
  public Optional<Opened> open(PracticeScope scope, UUID person, String sessionToken) {
    var secret = SecretToken.randomBytes(AuthenticatorCodes.SECRET_BYTES);
    var closed = secretBox.close(secret, person);
    return transactions.run(
        scope,
        connection ->
            Sessions.keepSecret(connection, sessionToken, closed)
                ? Optional.of(
                    new Opened(Accounts.emailOf(connection, person), Base32.encode(secret)))
                : Optional.empty());
  }

  /**
   * @param code can be null
   */
  public Answer finish(PracticeScope scope, UUID person, String sessionToken, String code) {
    var closed =
        transactions
            .run(scope, connection -> Sessions.secretOf(connection, sessionToken))
            .orElse(null);
    if (closed == null) {
      return new Answer(Result.SESSION_ENDED, null);
    }
    var step = AuthenticatorCodes.stepOf(code, secretBox.open(closed, person), clock.instant());
    if (step.isEmpty()) {
      return new Answer(Result.WRONG_CODE, null);
    }
    return transactions.run(
        scope,
        connection -> {
          Accounts.hold(connection, person);
          var now = clock.instant();
          var token =
              sessions.goOn(connection, sessionToken, Step.NEW_APP, closed, Step.SAVE_CODES, now);
          if (token.isEmpty()) {
            var waits = Sessions.isAt(connection, sessionToken, Step.NEW_APP, now);
            return new Answer(waits ? Result.KEY_REPLACED : Result.SESSION_ENDED, null);
          }
          Accounts.connectApp(connection, person, closed, step.getAsLong());
          history.record(
              connection, HistoryEvent.AUTHENTICATOR_CONNECTED, Actor.person(person), person);
          return new Answer(Result.CONNECTED, token.get());
        });
  }
}
