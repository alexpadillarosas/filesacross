package com.filesacross.core.signin;

import com.filesacross.core.database.Transactions;
import com.filesacross.core.encryption.SecretBox;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.Accounts.Finished;
import com.filesacross.core.signin.Tries.Scope;
import jakarta.enterprise.context.ApplicationScoped;
import java.net.InetAddress;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * Signs a person in with an email address, a password and an authenticator code. Whatever is wrong,
 * the same work is done and the same answer given, so neither the words nor the time reveal whether
 * an account exists, is locked, or which part was wrong.
 */
@ApplicationScoped
public class SignIn {

  /** Why a try was refused. Only the History knows. */
  enum Reason {
    UNKNOWN_ACCOUNT,
    WRONG_PASSWORD,
    WRONG_CODE,
    USED_CODE,
    LOCKED
  }

  /**
   * What somebody typed. Each text can be null.
   *
   * @param address where the visitor comes from
   * @param earlierToken of a session in the same browser, which the new one replaces, or null
   */
  public record Attempt(
      String email, String password, String code, InetAddress address, String earlierToken) {}

  private record Checked(Optional<Finished> account, boolean passwordFits, OptionalLong step) {}

  private final Transactions transactions;
  private final SecretBox secretBox;
  private final Passwords passwords;
  private final Sessions sessions;
  private final History history;
  private final Clock clock;

  private final Nobody nobody;
  private final RunningTries running = new RunningTries();

  public SignIn(
      Transactions transactions,
      SecretBox secretBox,
      Passwords passwords,
      Sessions sessions,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.secretBox = secretBox;
    this.passwords = passwords;
    this.sessions = sessions;
    this.history = history;
    this.clock = clock;
    this.nobody = new Nobody(secretBox, passwords, clock, Duration.ofSeconds(8));
  }

  public SignInResult signIn(Attempt attempt) {
    var addressKey = Tries.keyOf(attempt.address());
    return running.run(addressKey, () -> signIn(attempt, addressKey));
  }

  private SignInResult signIn(Attempt attempt, byte[] addressKey) {
    // From here on the History has only the start of the block, and not each try. Its entries stay
    // forever, so otherwise one address could fill it.
    if (transactions.run(
        connection -> Tries.isLocked(connection, Scope.ADDRESS, addressKey, clock.instant()))) {
      return new SignInResult.AddressBlocked();
    }
    // Before anything depends on the account, so that this one time doesn't show either.
    var standIn = nobody.get();

    var email = EmailAddress.of(attempt.email()).map(EmailAddress::value).orElse("");
    var account = transactions.run(connection -> Accounts.finished(connection, email));
    var checked = check(account, account.orElse(standIn), attempt);

    // Apart from the next one, which must not hold old counts while it waits for its own.
    transactions.run(connection -> {
      Tries.deleteOld(connection, clock.instant());
      return null;
    });
    // Its own transaction, and nothing follows it that could undo the count (AD-6).
    return transactions.run(connection -> {
      var now = clock.instant();
      var fromAddress = Tries.hold(connection, Scope.ADDRESS, addressKey, now);
      if (fromAddress.isLocked()) {
        return new SignInResult.AddressBlocked();
      }
      var accountKey = Tries.keyOf(email);
      var forAccount = Tries.hold(connection, Scope.ACCOUNT, accountKey, now);
      var problem = problemWith(connection, checked, forAccount);
      if (problem.isPresent()) {
        refuse(connection, problem.get(), checked, forAccount, fromAddress);
        return new SignInResult.Refused();
      }
      Tries.forget(connection, Scope.ACCOUNT, accountKey);
      return new SignInResult.SignedIn(
          start(connection, checked.account().orElseThrow().id(), attempt, now));
    });
  }

  /** Always opens a secret, checks a password and checks a code. */
  private Checked check(Optional<Finished> account, Finished compared, Attempt attempt) {
    var secret = secretBox.open(compared.closedSecret(), compared.id());
    var password = attempt.password();
    var usable = password != null && !Passwords.isTooLong(password);
    var fits = passwords.matches(usable ? password : "", compared.passwordHash());
    return new Checked(
        account,
        usable && fits,
        AuthenticatorCodes.stepOf(attempt.code(), secret, clock.instant()));
  }

  private static Optional<Reason> problemWith(
      Connection connection, Checked checked, Tries forAccount) throws SQLException {
    if (forAccount.isLocked()) {
      return Optional.of(Reason.LOCKED);
    }
    if (checked.account().isEmpty()) {
      return Optional.of(Reason.UNKNOWN_ACCOUNT);
    }
    if (!checked.passwordFits()) {
      return Optional.of(Reason.WRONG_PASSWORD);
    }
    if (checked.step().isEmpty()) {
      return Optional.of(Reason.WRONG_CODE);
    }
    return Accounts.useCode(connection, checked.account().get(), checked.step().getAsLong())
        ? Optional.empty()
        : Optional.of(Reason.USED_CODE);
  }

  private void refuse(
      Connection connection, Reason reason, Checked checked, Tries forAccount, Tries fromAddress)
      throws SQLException {
    var subject = checked.account().map(Finished::id).orElse(null);
    history.record(
        connection,
        HistoryEvent.SIGN_IN_REFUSED,
        Actor.VISITOR,
        subject,
        Detail.of(Detail.Name.REASON, reason));
    if (forAccount.addWrong()) {
      recordLock(connection, HistoryEvent.SIGN_IN_LOCKED, subject, forAccount);
    }
    if (fromAddress.addWrong()) {
      recordLock(connection, HistoryEvent.ADDRESS_BLOCKED, null, fromAddress);
    }
  }

  private void recordLock(Connection connection, HistoryEvent event, UUID subject, Tries tries)
      throws SQLException {
    history.record(
        connection,
        event,
        Actor.VISITOR,
        subject,
        Detail.of(Detail.Name.WRONG_TRIES, tries.wrong()),
        Detail.of(
            Detail.Name.MINUTES, SettingValues.time(connection, Setting.SIGN_IN_LOCK).toMinutes()));
  }

  private String start(Connection connection, UUID person, Attempt attempt, Instant now)
      throws SQLException {
    if (attempt.earlierToken() != null) {
      sessions.end(connection, attempt.earlierToken());
    }
    var token = sessions.start(connection, person, now);
    history.record(connection, HistoryEvent.SIGNED_IN, Actor.person(person), person);
    return token;
  }
}
