package com.filesacross.core.signin;

import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.encryption.SecretBox;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Caller.Step;
import com.filesacross.core.gate.RefusedException;
import com.filesacross.core.gate.Role;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.Accounts.Finished;
import com.filesacross.core.signin.RememberedComputers.Fit;
import com.filesacross.core.signin.RememberedComputers.Found;
import com.filesacross.core.signin.RememberedComputers.Remembered;
import com.filesacross.core.signin.Tries.Scope;
import jakarta.enterprise.context.ApplicationScoped;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.Function;
import org.jboss.logging.Logger;

/**
 * Signs a person in with an email address, a password and one more proof: a code of the
 * authenticator app, a recovery code, or a computer that is remembered. Whatever is wrong, the same
 * work is done and the same answer given, so neither the words nor the time reveal whether an
 * account exists, is locked, or which part was wrong.
 */
@ApplicationScoped
public class SignIn {

  /** Why a try was refused. Only the History knows. */
  enum Reason {
    UNKNOWN_ACCOUNT,
    WRONG_PASSWORD,
    /** Also when no code was typed, and this computer isn't remembered for this person. */
    WRONG_CODE,
    USED_CODE,
    /** Also one that was used, or that belongs to an earlier set. */
    WRONG_RECOVERY_CODE,
    LOCKED,
    /** Also one that is unknown. */
    WRONG_PASSKEY,
    /** The device doesn't say whose passkey it is, so it couldn't be used for signing in. */
    PASSKEY_WITHOUT_OWNER,
    /** A right one, before two were used. Only the old way lets the person in. */
    PASSKEYS_INCOMPLETE,
    /** Its counter didn't go up, so another device may have the same key. */
    PASSKEY_COPIED
  }

  /** What was shown beside the password. */
  enum Method {
    AUTHENTICATOR_CODE,
    RECOVERY_CODE,
    REMEMBERED_COMPUTER,
    /** Without a password. See {@link Passkeys}. */
    PASSKEY
  }

  /**
   * What somebody typed. Each text can be null.
   *
   * @param recoveryCode takes the place of the code
   * @param remember whether this computer should need no code next time
   * @param address where the visitor comes from
   * @param earlierToken of a session in the same browser, which the new one replaces, or null
   * @param computerToken from an earlier sign-in on this computer, or null
   */
  public record Attempt(
      String email,
      String password,
      String code,
      String recoveryCode,
      boolean remember,
      InetAddress address,
      String earlierToken,
      String computerToken) {

    private Method method() {
      if (recoveryCode != null && !recoveryCode.isBlank()) {
        return Method.RECOVERY_CODE;
      }
      return code == null || code.isBlank()
          ? Method.REMEMBERED_COMPUTER
          : Method.AUTHENTICATOR_CODE;
    }
  }

  /** What a signed-in person typed again. Each text can be null. */
  public record Confirmation(
      PracticeScope scope, UUID person, String password, String code, InetAddress address) {}

  /**
   * Takes the place of the account in the statements that follow something wrong. No ID is like
   * this one, so they find and change nothing.
   */
  private static final Finished NO_ACCOUNT =
      new Finished(new UUID(0, 0), Role.SUPER_ADMIN, "", new byte[0]);

  private record Checked(Optional<Finished> account, boolean passwordFits, OptionalLong step) {}

  /** The work that is left when nobody is locked, in the transaction that counts the tries. */
  private interface Decision<T> {
    T decide(Connection connection, Tries forAccount, Tries fromAddress, Instant now)
        throws SQLException;
  }

  /** The same without an account that can be locked. */
  interface AddressDecision<T> {
    T decide(Connection connection, Tries fromAddress, Instant now) throws SQLException;
  }

  /** What follows a password and a code that were right, in the same transaction. */
  interface Confirmed<T> {
    T then(Connection connection, Instant now) throws SQLException;
  }

  /**
   * @param blocked the count of the address when this try started its block, or null
   */
  private record Decided<T>(T result, Tries blocked) {}

  private static final Logger LOG = Logger.getLogger(SignIn.class);

  private final Transactions transactions;
  private final SecretBox secretBox;
  private final Passwords passwords;
  private final Sessions sessions;
  private final RecoveryCodes recoveryCodes;
  private final RememberedComputers computers;
  private final History history;
  private final Clock clock;

  private final Nobody nobody;

  /** Of one visitor address. */
  private static final int TRIES_AT_ONCE = 5;

  private final RunningTries<ByteBuffer> running = new RunningTries<>(TRIES_AT_ONCE);

  public SignIn(
      Transactions transactions,
      SecretBox secretBox,
      Passwords passwords,
      Sessions sessions,
      RecoveryCodes recoveryCodes,
      RememberedComputers computers,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.secretBox = secretBox;
    this.passwords = passwords;
    this.sessions = sessions;
    this.recoveryCodes = recoveryCodes;
    this.computers = computers;
    this.history = history;
    this.clock = clock;
    this.nobody = new Nobody(secretBox, passwords, clock, Duration.ofSeconds(8));
  }

  public SignInResult signIn(Attempt attempt) {
    var addressKey = Tries.keyOf(attempt.address());
    return running.run(ByteBuffer.wrap(addressKey), () -> signIn(attempt, addressKey));
  }

  /** Makes new recovery codes, after the password and a code. Wrong ones count as in a sign-in. */
  public NewCodesResult makeRecoveryCodes(Confirmation typed) {
    var addressKey = Tries.keyOf(typed.address());
    return running.run(ByteBuffer.wrap(addressKey), () -> makeRecoveryCodes(typed, addressKey));
  }

  /**
   * Changes the password, after the one so far and a code, also on a remembered computer. Wrong
   * ones count as in a sign-in, so nobody can guess a password here that the sign-in protects.
   *
   * @param own whose request this is. That session stays
   */
  public NewPasswordResult changePassword(Confirmation typed, SignedIn own, String newPassword) {
    if (newPassword == null
        || !Passwords.isTooLong(newPassword) && Passwords.isTooShort(newPassword)) {
      return new NewPasswordResult.TooShort();
    }
    if (Passwords.isTooLong(newPassword)) {
      return new NewPasswordResult.TooLong();
    }
    var addressKey = Tries.keyOf(typed.address());
    return running.run(
        ByteBuffer.wrap(addressKey), () -> changePassword(typed, own, newPassword, addressKey));
  }

  /**
   * Does something for a signed-in person, after the password and a code. Wrong ones count as in a
   * sign-in.
   *
   * @param own whose request this is
   */
  <T> T confirm(Confirmation typed, SignedIn own, T refused, T blocked, Confirmed<T> then) {
    return whileFew(
        typed.address(),
        blocked,
        addressKey -> {
          var person = own.person();
          var scope = typed.scope();
          var account =
              transactions
                  .run(scope, connection -> Accounts.finished(connection, person))
                  .orElseThrow(SignIn::sessionEnded); // reset at this moment
          var email = transactions.run(scope, connection -> Accounts.emailOf(connection, person));
          var checked = check(Optional.of(account), account, typed.password(), typed.code());
          return decide(
              scope,
              addressKey,
              email,
              blocked,
              (connection, forAccount, fromAddress, now) -> {
                if (Sessions.callerNow(connection, own, now) instanceof Caller.Visitor) {
                  throw sessionEnded();
                }
                var problem =
                    problemWithCode(connection, checked, problemWithPassword(checked, forAccount));
                if (problem.isPresent()) {
                  refuse(
                      connection,
                      HistoryEvent.CONFIRMATION_REFUSED,
                      Actor.person(person),
                      problem.get(),
                      person,
                      forAccount,
                      fromAddress);
                  return refused;
                }
                forAccount.forget();
                return then.then(connection, now);
              });
        });
  }

  /** Only a few at once from one address, and none while it is blocked. */
  <T> T whileFew(InetAddress address, T blocked, Function<byte[], T> work) {
    var addressKey = Tries.keyOf(address);
    return running.run(
        ByteBuffer.wrap(addressKey),
        () -> isBlocked(addressKey) ? blocked : work.apply(addressKey));
  }

  private SignInResult signIn(Attempt attempt, byte[] addressKey) {
    // From here on the History has only the start of the block, and not each try. Its entries stay
    // forever, so otherwise one address could fill it.
    if (isBlocked(addressKey)) {
      return new SignInResult.AddressBlocked();
    }
    // Before anything depends on the account, so that this one time doesn't show either.
    var standIn = nobody.get();

    var email = EmailAddress.of(attempt.email()).map(EmailAddress::value).orElse("");
    // A try with an unknown address belongs to no practice, like its entry in the History.
    var scope =
        transactions
            .run(PracticeScope.NONE, connection -> Lookups.person(connection, email))
            .orElse(PracticeScope.PLATFORM);
    var account = transactions.run(scope, connection -> Accounts.finished(connection, email));
    var checked = check(account, account.orElse(standIn), attempt.password(), attempt.code());

    // Apart from the next one, which must not hold old counts while it waits for its own.
    transactions.run(
        scope,
        connection -> {
          Tries.deleteOld(connection, clock.instant());
          RememberedComputers.deleteOld(connection, clock.instant());
          return null;
        });
    SignInResult result =
        decide(
            scope,
            addressKey,
            email,
            new SignInResult.AddressBlocked(),
            (connection, forAccount, fromAddress, now) -> {
              var person = checked.account().map(Finished::id).orElse(null);
              var computer = computers.find(connection, attempt.computerToken(), person, now);
              var problem = problemWith(connection, checked, forAccount, attempt, computer, now);
              // Whatever else was right or wrong, or it would show here.
              computers.forgetWhenWrong(connection, computer);
              if (problem.isPresent()) {
                refuse(
                    connection,
                    HistoryEvent.SIGN_IN_REFUSED,
                    Actor.VISITOR,
                    problem.get(),
                    person,
                    forAccount,
                    fromAddress);
                return new SignInResult.Refused();
              }
              forAccount.forget();
              return start(connection, checked.account().orElseThrow(), attempt, computer, now);
            });
    if (!(result instanceof SignInResult.AddressBlocked)) {
      afterwards(() -> computers.forgetElsewhere(attempt.computerToken(), scope));
    }
    if (result instanceof SignInResult.SignedIn && attempt.earlierToken() != null) {
      // One of another practice, in the same browser. Otherwise it has ended already.
      afterwards(() -> sessions.end(attempt.earlierToken()));
    }
    return result;
  }

  /** The try is decided and stored, so a problem with what follows doesn't change its answer. */
  static void afterwards(Runnable work) {
    try {
      work.run();
    } catch (RuntimeException e) {
      LOG.errorf("Something after a decided try didn't work: %s", ErrorSummary.of(e));
    }
  }

  private NewCodesResult makeRecoveryCodes(Confirmation typed, byte[] addressKey) {
    if (isBlocked(addressKey)) {
      return new SignInResult.AddressBlocked();
    }
    var person = typed.person();
    var scope = typed.scope();
    var account = transactions.run(scope, connection -> Accounts.finished(connection, person));
    if (account.isEmpty()) {
      refuseWithoutPassword(person);
      return new SignInResult.Refused(); // reset at this moment
    }
    var email = transactions.run(scope, connection -> Accounts.emailOf(connection, person));
    var checked = check(account, account.get(), typed.password(), typed.code());
    return decide(
        scope,
        addressKey,
        email,
        new SignInResult.AddressBlocked(),
        (connection, forAccount, fromAddress, now) -> {
          var problem =
              problemWithCode(connection, checked, problemWithPassword(checked, forAccount));
          if (problem.isPresent()) {
            refuse(
                connection,
                HistoryEvent.CONFIRMATION_REFUSED,
                Actor.person(person),
                problem.get(),
                person,
                forAccount,
                fromAddress);
            return new SignInResult.Refused();
          }
          forAccount.forget();
          return new NewCodesResult.Made(recoveryCodes.makeInstead(connection, person, now));
        });
  }

  private NewPasswordResult changePassword(
      Confirmation typed, SignedIn own, String newPassword, byte[] addressKey) {
    if (isBlocked(addressKey)) {
      return new SignInResult.AddressBlocked();
    }
    var person = own.person();
    var scope = typed.scope();
    // Before anything expensive, and once more when it is this one's turn.
    var limit = transactions.run(scope, connection -> waitUntil(connection, person));
    if (limit.isPresent()) {
      return new NewPasswordResult.Limit(limit.get());
    }
    var account = transactions.run(scope, connection -> Accounts.finished(connection, person));
    if (account.isEmpty()) {
      refuseWithoutPassword(person);
      throw sessionEnded(); // reset at this moment
    }
    var email = transactions.run(scope, connection -> Accounts.emailOf(connection, person));
    var checked = check(account, account.get(), typed.password(), typed.code());
    // Also when something is wrong, so that the time doesn't show what.
    var hash = passwords.hash(newPassword);
    return decide(
        scope,
        addressKey,
        email,
        new SignInResult.AddressBlocked(),
        (connection, forAccount, fromAddress, now) -> {
          // Reset, removed or signed out while this waited. Then nothing is counted.
          if (Sessions.callerNow(connection, own, now) instanceof Caller.Visitor) {
            throw sessionEnded();
          }
          var wait = waitUntil(connection, person);
          if (wait.isPresent()) {
            return new NewPasswordResult.Limit(wait.get());
          }
          var problem =
              problemWithCode(connection, checked, problemWithPassword(checked, forAccount));
          if (problem.isPresent()) {
            refuse(
                connection,
                HistoryEvent.CONFIRMATION_REFUSED,
                Actor.person(person),
                problem.get(),
                person,
                forAccount,
                fromAddress);
            return new SignInResult.Refused();
          }
          forAccount.forget();
          if (Passwords.areSame(newPassword, typed.password())) {
            return new NewPasswordResult.SameAsBefore();
          }
          Accounts.changePassword(connection, person, hash);
          // Whoever knew the old one may have begun with passkeys. The person is held, so nothing
          // else changes these at this moment.
          var ended = Sessions.endOthers(connection, own);
          Sessions.keepWithoutPasskey(connection, own);
          var unfinished = Passkeys.deleteUnfinished(connection, person);
          history.record(
              connection,
              HistoryEvent.PASSWORD_CHANGED,
              Actor.person(person),
              person,
              Detail.of(Detail.Name.SESSIONS, ended));
          Passkeys.recordRemoval(
              connection, history, person, Actor.person(person), unfinished, now);
          Outbox.tell(
              connection,
              person,
              person,
              email,
              Wordings.letter(
                  connection,
                  Template.PASSWORD_CHANGED,
                  Map.of(Field.HELP, Letter.help(checked.account().orElseThrow().role()))),
              now);
          return new NewPasswordResult.Changed();
        });
  }

  /**
   * Nothing when the person can change the password now, or else the moment when it is possible.
   */
  private Optional<Instant> waitUntil(Connection connection, UUID person) throws SQLException {
    var day = Duration.ofDays(1);
    try (var question =
        connection.prepareStatement(
            """
            SELECT happened_at FROM core.history
            WHERE subject_id = ? AND type = ? AND happened_at > ?
            ORDER BY happened_at DESC OFFSET ? LIMIT 1\
            """)) {
      question.setObject(1, person);
      question.setString(2, HistoryEvent.PASSWORD_CHANGED.name());
      question.setObject(3, clock.instant().minus(day).atOffset(ZoneOffset.UTC));
      question.setInt(4, SettingValues.count(connection, Setting.PASSWORD_CHANGES_PER_DAY) - 1);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(answer.getObject(1, OffsetDateTime.class).toInstant().plus(day))
            : Optional.empty();
      }
    }
  }

  /** Whoever signs in with passkeys has nothing here to change. */
  private void refuseWithoutPassword(UUID person) {
    if (transactions.run(
        PracticeScope.PLATFORM, connection -> Accounts.hasOnlyPasskeys(connection, person))) {
      throw new RefusedException(com.filesacross.core.gate.Decision.NOT_ALLOWED);
    }
  }

  private static RefusedException sessionEnded() {
    return new RefusedException(com.filesacross.core.gate.Decision.NOT_SIGNED_IN);
  }

  private boolean isBlocked(byte[] addressKey) {
    return transactions.run(
        PracticeScope.NONE,
        connection -> Tries.isLocked(connection, Scope.ADDRESS, addressKey, clock.instant()));
  }

  /** Its own transaction, and nothing follows it that could undo the count (AD-6). */
  private <T> T decide(
      PracticeScope scope, byte[] addressKey, String email, T whenBlocked, Decision<T> decision) {
    return decide(
        scope,
        addressKey,
        whenBlocked,
        (connection, fromAddress, now) ->
            decision.decide(
                connection,
                Tries.hold(connection, Scope.ACCOUNT, Tries.keyOf(email), now),
                fromAddress,
                now));
  }

  /** The same without an account that can be locked. */
  <T> T decide(PracticeScope scope, byte[] addressKey, T whenBlocked, AddressDecision<T> decision) {
    var decided =
        transactions.run(
            scope,
            connection -> {
              var now = clock.instant();
              var fromAddress = Tries.hold(connection, Scope.ADDRESS, addressKey, now);
              if (fromAddress.isLocked()) {
                return new Decided<>(whenBlocked, null);
              }
              var result = decision.decide(connection, fromAddress, now);
              return new Decided<>(result, fromAddress.startsLock() ? fromAddress : null);
            });
    if (decided.blocked() != null) {
      // An address belongs to no practice, whoever's account was tried last.
      afterwards(() ->
          transactions.run(
              PracticeScope.PLATFORM,
              connection -> {
                recordLock(connection, HistoryEvent.ADDRESS_BLOCKED, null, decided.blocked());
                return null;
              }));
    }
    return decided.result();
  }

  /** Always opens a secret, checks a password and checks a code. */
  private Checked check(
      Optional<Finished> account, Finished compared, String password, String code) {
    var secret = secretBox.open(compared.closedSecret(), compared.id());
    var usable = password != null && !Passwords.isTooLong(password);
    var fits = passwords.matches(usable ? password : "", compared.passwordHash());
    return new Checked(
        account, usable && fits, AuthenticatorCodes.stepOf(code, secret, clock.instant()));
  }

  /** Runs the same statements whatever was wrong before, and then they use nothing up. */
  private static Optional<Reason> problemWith(
      Connection connection,
      Checked checked,
      Tries forAccount,
      Attempt attempt,
      Found computer,
      Instant now)
      throws SQLException {
    var before = problemWithPassword(checked, forAccount);
    if (attempt.method() == Method.AUTHENTICATOR_CODE) {
      return problemWithCode(connection, checked, before);
    }
    var account = before.isEmpty() ? checked.account().orElseThrow() : NO_ACCOUNT;
    var person = Accounts.holdUnchanged(connection, account) ? account.id() : NO_ACCOUNT.id();
    if (attempt.method() == Method.RECOVERY_CODE) {
      var used = RecoveryCodes.use(connection, person, attempt.recoveryCode(), now);
      return before.or(() -> used ? Optional.empty() : Optional.of(Reason.WRONG_RECOVERY_CODE));
    }
    var fits = person.equals(account.id()) && computer.fit() == Fit.FITS;
    var held =
        RememberedComputers.holdUnchanged(
            connection, fits ? computer.id() : NO_ACCOUNT.id(), attempt.computerToken());
    // Without a complete set of recovery codes the code is needed, because new ones are made then.
    var complete = RecoveryCodes.areComplete(connection, person);
    return before.or(() -> held && complete ? Optional.empty() : Optional.of(Reason.WRONG_CODE));
  }

  private static Optional<Reason> problemWithPassword(Checked checked, Tries forAccount) {
    if (forAccount.isLocked()) {
      return Optional.of(Reason.LOCKED);
    }
    if (checked.account().isEmpty()) {
      return Optional.of(Reason.UNKNOWN_ACCOUNT);
    }
    return checked.passwordFits() ? Optional.empty() : Optional.of(Reason.WRONG_PASSWORD);
  }

  /**
   * @param before what was wrong already, so that the code isn't used up
   */
  private static Optional<Reason> problemWithCode(
      Connection connection, Checked checked, Optional<Reason> before) throws SQLException {
    var step = checked.step();
    var usable = before.isEmpty() && step.isPresent();
    var used =
        Accounts.useCode(
            connection, usable ? checked.account().orElseThrow() : NO_ACCOUNT, step.orElse(0));
    if (used || before.isPresent()) {
      return before;
    }
    return Optional.of(step.isEmpty() ? Reason.WRONG_CODE : Reason.USED_CODE);
  }

  private void refuse(
      Connection connection,
      HistoryEvent event,
      Actor actor,
      Reason reason,
      UUID subject,
      Tries forAccount,
      Tries fromAddress)
      throws SQLException {
    history.record(connection, event, actor, subject, Detail.of(Detail.Name.REASON, reason));
    forAccount.addWrong();
    if (forAccount.startsLock()) {
      recordLock(connection, HistoryEvent.SIGN_IN_LOCKED, subject, forAccount);
    }
    fromAddress.addWrong();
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

  /** Everything was right, and the person is held. */
  private SignInResult start(
      Connection connection, Finished account, Attempt attempt, Found computer, Instant now)
      throws SQLException {
    var person = account.id();
    var method = attempt.method();
    var remembered = Optional.<Remembered>empty();
    Step missing = null;
    switch (method) {
      case RECOVERY_CODE -> {
        // Whoever has the old phone must not get in, also not through a computer, a session or a
        // passkey that would count later.
        Accounts.stopApp(connection, person);
        var computersForgotten = RememberedComputers.deleteAll(connection, person);
        var unfinished = Passkeys.deleteUnfinished(connection, person);
        var sessionsEnded = sessions.endOthers(connection, person, null);
        history.record(
            connection,
            HistoryEvent.RECOVERY_CODE_USED,
            Actor.person(person),
            person,
            Detail.of(Detail.Name.COMPUTERS, computersForgotten),
            Detail.of(Detail.Name.SESSIONS, sessionsEnded));
        Passkeys.recordRemoval(connection, history, person, Actor.person(person), unfinished, now);
        missing = Step.NEW_APP;
      }
      case REMEMBERED_COMPUTER -> remembered = Optional.of(computers.use(connection, computer));
      case AUTHENTICATOR_CODE -> {
        if (attempt.remember()) {
          remembered = computers.remember(connection, person, account.role(), now);
        }
        if (computer.fit() == Fit.FITS) {
          if (remembered.isPresent()) {
            RememberedComputers.delete(connection, computer); // the same one, remembered again
          } else {
            computers.forgetUnticked(connection, computer);
          }
        }
        missing = RecoveryCodes.areComplete(connection, person) ? null : Step.SAVE_CODES;
      }
    }
    if (attempt.earlierToken() != null) {
      sessions.end(connection, attempt.earlierToken(), now);
    }
    var token = sessions.start(connection, person, missing, now);
    history.record(
        connection,
        HistoryEvent.SIGNED_IN,
        Actor.person(person),
        person,
        Detail.of(Detail.Name.METHOD, method));
    return new SignInResult.SignedIn(token, remembered);
  }
}
