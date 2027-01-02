package com.filesacross.core.signin;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.RefusedException;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.signin.PasskeyChallenges.Purpose;
import com.filesacross.core.signin.PasskeyCheck.NewPasskey;
import com.filesacross.core.signin.PasskeyCheck.PasskeyAnswer;
import com.filesacross.core.signin.PasskeyProofs.Judged;
import com.filesacross.core.signin.PasskeyResult.Done;
import com.filesacross.core.signin.PasskeyResult.Not;
import com.filesacross.core.signin.PasskeyResult.Problem;
import com.filesacross.core.signin.PasskeyTable.Stored;
import com.filesacross.core.signin.SignIn.Confirmation;
import com.filesacross.core.signin.SignIn.Confirmed;
import com.filesacross.core.signin.SignIn.Method;
import com.filesacross.core.signin.SignIn.Reason;
import jakarta.enterprise.context.ApplicationScoped;
import java.net.InetAddress;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The passkeys of the Super Admin. Two are needed, and each counts only from its first use on. With
 * the second first use, everything else that let the Super Admin in ends in the same transaction.
 * Until then all of it works as before, and no passkey signs anybody in on the page for signing in.
 */
@ApplicationScoped
public class Passkeys {

  /** So many are needed, and there are never fewer once the old way has gone. */
  private static final int NEEDED = 2;

  /** Together with a replacement that is added before an old one is removed. */
  private static final int MOST = NEEDED + 1;

  private static final int LONGEST_NAME = 60;

  /** Of one visitor address, on the page for signing in. */
  private static final int OPEN_QUESTIONS = 20;

  /**
   * What a browser needs to use a passkey.
   *
   * @param challenge what the passkey signs, as Base64 for web addresses
   * @param address the web address that the passkey was made for
   * @param allowed the passkeys that can answer, or none for whichever the device has
   * @param seconds how long the question works
   */
  public record Question(String challenge, String address, List<String> allowed, long seconds) {}

  /**
   * What a browser needs to make a passkey.
   *
   * @param owner what the device keeps about the person: an ID that says nothing by itself
   * @param email which the device shows beside the passkey
   * @param algorithms by their numbers, the preferred one first
   * @param present the passkeys that are there already. A device that has one makes no other
   */
  public record NewQuestion(
      String challenge,
      String address,
      String owner,
      String email,
      List<Integer> algorithms,
      List<String> present,
      long seconds) {}

  /**
   * @param canBeCopied whether the device can give it to another one, such as through an account
   *     that both share
   * @param lastUsedAt null until its first use
   * @param ofThisSession whether it opened the session that asks
   */
  public record Listed(
      UUID id,
      String name,
      boolean canBeCopied,
      Instant addedAt,
      Instant lastUsedAt,
      boolean ofThisSession) {}

  /**
   * @param complete whether only passkeys let the person in
   */
  public record All(boolean complete, List<Listed> passkeys) {}

  /**
   * What the person shows before a change: a passkey in use, or before there are two the password
   * and a code. Each part can be null.
   */
  public record Proof(String password, String code, PasskeyAnswer passkey, InetAddress address) {}

  /** Where a new passkey is made and used for the first time. */
  public sealed interface Place {
    /** The hash of what only this browser holds. */
    byte[] holder();
  }

  /** In a session of the Super Admin. */
  public record InSession(SignedIn who) implements Place {
    @Override
    public byte[] holder() {
      return who.session();
    }
  }

  /** With a link of the private command, in the browser that opened it last. */
  public record WithLink(byte[] holder) implements Place {
    /**
     * @param token that the browser got when it opened the link, or null
     */
    public static WithLink of(String token) {
      return new WithLink(SecretToken.hash(token == null ? "" : token));
    }
  }

  /**
   * @param token that only this browser gets, and must send with the answer
   */
  public record Started(String token, Question question) {}

  private final Transactions transactions;
  private final PasskeyProofs proofs;
  private final SignIn signIn;
  private final Sessions sessions;
  private final Gate gate;
  private final History history;
  private final Clock clock;

  Passkeys(
      Transactions transactions,
      PasskeyProofs proofs,
      SignIn signIn,
      Sessions sessions,
      Gate gate,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.proofs = proofs;
    this.signIn = signIn;
    this.sessions = sessions;
    this.gate = gate;
    this.history = history;
    this.clock = clock;
  }

  // Signing in ------------------------------------------------------------------------------------

  /**
   * The same for everybody: nothing in it depends on whether there is any passkey.
   *
   * @param earlier token of the question that this browser asked for before, or null. The new one
   *     takes its place, so pressing again and again doesn't use up what the address may hold
   */
  public PasskeyResult<Started> startSignIn(String earlier, InetAddress address) {
    return signIn.whileFew(
        address,
        not(Problem.ADDRESS_BLOCKED),
        addressKey ->
            transactions.run(
                PracticeScope.PLATFORM,
                connection -> {
                  var now = clock.instant();
                  if (earlier != null) {
                    PasskeyChallenges.forgetSignIn(connection, SecretToken.hash(earlier));
                  }
                  if (PasskeyChallenges.openFrom(connection, addressKey, now) >= OPEN_QUESTIONS) {
                    return not(Problem.ADDRESS_BLOCKED);
                  }
                  var token = SecretToken.next();
                  var challenge =
                      PasskeyChallenges.make(
                          connection,
                          SecretToken.hash(token),
                          Purpose.SIGN_IN,
                          null,
                          addressKey,
                          now);
                  return new Done<>(new Started(token, proofs.question(challenge, List.of())));
                }));
  }

  /**
   * @param token of {@link #startSignIn}, or null
   * @param earlierToken of a session in the same browser, which the new one replaces, or null
   * @return the token of the new session
   */
  public PasskeyResult<String> signIn(
      String token, PasskeyAnswer answer, InetAddress address, String earlierToken) {
    PasskeyResult<String> blocked = not(Problem.ADDRESS_BLOCKED);
    var result =
        signIn.<PasskeyResult<String>>whileFew(
            address,
            blocked,
            addressKey -> {
              var judged =
                  proofs.judge(
                      SecretToken.hash(token == null ? "" : token), Purpose.SIGN_IN, answer);
              return judged.asked()
                  ? signIn.<PasskeyResult<String>>decide(
                      PracticeScope.PLATFORM,
                      addressKey,
                      blocked,
                      (connection, fromAddress, now) ->
                          signIn(connection, judged, earlierToken, fromAddress, now))
                  : not(Problem.QUESTION_ENDED);
            });
    if (result instanceof Done && earlierToken != null) {
      // One of somebody of a practice, in the same browser. Otherwise it has ended already.
      SignIn.afterwards(() -> sessions.end(earlierToken));
    }
    return result;
  }

  private PasskeyResult<String> signIn(
      Connection connection, Judged judged, String earlierToken, Tries fromAddress, Instant now)
      throws SQLException {
    var passkey = judged.passkey();
    if (passkey != null) {
      Accounts.hold(connection, passkey.person());
    }
    var problem = whyNotCounted(connection, judged, now);
    if (problem.isPresent()) {
      refuse(
          connection,
          HistoryEvent.SIGN_IN_REFUSED,
          Actor.VISITOR,
          passkey == null ? null : passkey.person(),
          problem.get(),
          fromAddress,
          now);
      return not(Problem.REFUSED);
    }
    if (earlierToken != null) {
      sessions.end(connection, earlierToken, now);
    }
    if (!passkey.isUsed()) {
      recordFirstUse(connection, passkey.person());
    }
    return new Done<>(startSession(connection, passkey, now));
  }

  /**
   * Why an answer lets nobody in. Without a reason it is counted. The person is held. Only for
   * somebody with two passkeys in use, because one of two isn't enough.
   */
  private static Optional<Reason> whyNotCounted(Connection connection, Judged judged, Instant now)
      throws SQLException {
    if (judged.problem() != null) {
      return Optional.of(judged.problem());
    }
    var passkey = judged.passkey();
    if (!isComplete(connection, passkey.person())) {
      return Optional.of(Reason.PASSKEYS_INCOMPLETE);
    }
    return count(connection, judged, now) ? Optional.empty() : Optional.of(Reason.WRONG_PASSKEY);
  }

  private static boolean count(Connection connection, Judged judged, Instant now)
      throws SQLException {
    return PasskeyTable.use(connection, judged.passkey().id(), judged.counter(), now);
  }

  private static boolean isComplete(Connection connection, UUID person) throws SQLException {
    return Accounts.hasOnlyPasskeys(connection, person)
        && usedOnes(PasskeyTable.of(connection, person)) >= NEEDED;
  }

  private static long usedOnes(List<Stored> passkeys) {
    return passkeys.stream().filter(Stored::isUsed).count();
  }

  /**
   * @param fromAddress or null with a link, which nobody can guess
   */
  private void refuse(
      Connection connection,
      HistoryEvent event,
      Actor actor,
      UUID subject,
      Reason reason,
      Tries fromAddress,
      Instant now)
      throws SQLException {
    history.record(connection, event, actor, subject, Detail.of(Detail.Name.REASON, reason));
    if (reason == Reason.PASSKEY_COPIED) {
      tell(connection, subject, Template.PASSKEY_COPIED, now);
    }
    // The device signed as it should, so nobody guessed anything.
    var wasRight = reason == Reason.PASSKEY_WITHOUT_OWNER || reason == Reason.PASSKEYS_INCOMPLETE;
    if (fromAddress != null && !wasRight) {
      fromAddress.addWrong();
    }
  }

  private String startSession(Connection connection, Stored passkey, Instant now)
      throws SQLException {
    var person = passkey.person();
    var token = sessions.startWith(connection, person, passkey.id(), now);
    history.record(
        connection,
        HistoryEvent.SIGNED_IN,
        Actor.person(person),
        person,
        Detail.of(Detail.Name.METHOD, Method.PASSKEY));
    return token;
  }

  // In a session ----------------------------------------------------------------------------------

  public All list(SignedIn who) {
    return transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          var person = who.person();
          var own = Sessions.passkeyOf(connection, who).orElse(null);
          return new All(
              Accounts.hasOnlyPasskeys(connection, person),
              PasskeyTable.of(connection, person).stream()
                  .map(one ->
                      new Listed(
                          one.id(),
                          one.name(),
                          one.canBeCopied(),
                          one.addedAt(),
                          one.lastUsedAt(),
                          one.id().equals(own)))
                  .toList());
        });
  }

  /**
   * The question for a passkey in use, which must confirm the next change. Before there are two,
   * the password and a code confirm it.
   *
   * @param removed the one to remove, or null to add one
   */
  public PasskeyResult<Question> askToConfirm(SignedIn who, UUID removed) {
    return transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          var now = clock.instant();
          // Held, so that the one to remove doesn't go at this moment.
          Accounts.hold(connection, who.person());
          checkAgain(connection, who, now);
          var present = PasskeyTable.of(connection, who.person());
          if (!Accounts.hasOnlyPasskeys(connection, who.person())) {
            return not(Problem.LIST_CHANGED);
          }
          var problem = removed == null ? whyNotAdd(present, true) : whyNotRemove(present, removed);
          if (problem.isPresent()) {
            return not(problem.get());
          }
          var purpose = removed == null ? Purpose.CONFIRM_ADD : Purpose.CONFIRM_REMOVE;
          var challenge =
              PasskeyChallenges.make(connection, who.session(), purpose, removed, null, now);
          return new Done<>(
              proofs.question(challenge, present.stream().filter(Stored::isUsed).toList()));
        });
  }

  /**
   * The first step to a new passkey in a session.
   *
   * @param typedName what the person calls the device. A wrong one is said before the device makes
   *     anything
   */
  public PasskeyResult<NewQuestion> startAdding(SignedIn who, String typedName, Proof proof) {
    var problem = whyWrong(TypedName.clean(typedName));
    if (problem.isPresent()) {
      return not(problem.get());
    }
    return confirmed(
        who,
        proof,
        Purpose.CONFIRM_ADD,
        null,
        (connection, now) -> askForNew(connection, new InSession(who), who.person(), now));
  }

  /** Every session that it opened ends at once, also this one. */
  public PasskeyResult<Void> remove(SignedIn who, UUID passkey, Proof proof) {
    return confirmed(
        who,
        proof,
        Purpose.CONFIRM_REMOVE,
        passkey,
        (connection, now) -> {
          var person = who.person();
          var present = PasskeyTable.of(connection, person);
          var problem =
              Accounts.hasOnlyPasskeys(connection, person)
                  ? whyNotRemove(present, passkey)
                  : whyUnknown(present, passkey);
          if (problem.isPresent()) {
            return not(problem.get());
          }
          // Its sessions end with it, in the order of Accounts.hold.
          var removed = new Removed(1, Sessions.openedWith(connection, person, passkey));
          PasskeyTable.delete(connection, passkey);
          recordRemoval(connection, history, person, Actor.person(person), removed, now);
          return new Done<>(null);
        });
  }

  private static Optional<Problem> whyNotAdd(List<Stored> present, boolean onlyPasskeys) {
    var most = onlyPasskeys && usedOnes(present) >= NEEDED ? MOST : NEEDED;
    return present.size() >= most ? Optional.of(Problem.TOO_MANY) : Optional.empty();
  }

  /** For somebody whom only passkeys let in. */
  private static Optional<Problem> whyNotRemove(List<Stored> present, UUID removed) {
    var others = present.stream().filter(one -> !one.id().equals(removed)).toList();
    return whyUnknown(present, removed)
        .or(() -> usedOnes(others) < NEEDED ? Optional.of(Problem.TOO_FEW) : Optional.empty());
  }

  private static Optional<Problem> whyUnknown(List<Stored> present, UUID wanted) {
    return present.stream().anyMatch(one -> one.id().equals(wanted))
        ? Optional.empty()
        : Optional.of(Problem.NOT_FOUND);
  }

  /**
   * Does something after a passkey in use has confirmed it, or before there are two after the
   * password and a code. So a session alone, such as a stolen one, changes nothing.
   */
  private <T> PasskeyResult<T> confirmed(
      SignedIn who, Proof proof, Purpose purpose, UUID target, Confirmed<PasskeyResult<T>> change) {
    var person = who.person();
    PasskeyResult<T> refused = not(Problem.REFUSED);
    PasskeyResult<T> blocked = not(Problem.ADDRESS_BLOCKED);
    Confirmed<PasskeyResult<T>> held =
        (connection, now) -> {
          Accounts.hold(connection, person);
          checkAgain(connection, who, now);
          return change.then(connection, now);
        };
    var onlyPasskeys =
        transactions.run(
            PracticeScope.PLATFORM, connection -> Accounts.hasOnlyPasskeys(connection, person));
    if (!onlyPasskeys) {
      return signIn.confirm(
          new Confirmation(
              PracticeScope.PLATFORM, person, proof.password(), proof.code(), proof.address()),
          who,
          refused,
          blocked,
          held);
    }
    if (proof.passkey() == null) {
      return not(Problem.LIST_CHANGED);
    }
    return signIn.whileFew(
        proof.address(),
        blocked,
        addressKey -> {
          var judged = proofs.judge(who.session(), purpose, proof.passkey());
          if (!judged.asked()) {
            return not(Problem.QUESTION_ENDED);
          }
          return signIn.decide(
              PracticeScope.PLATFORM,
              addressKey,
              blocked,
              (connection, fromAddress, now) -> {
                Accounts.hold(connection, person);
                checkAgain(connection, who, now);
                var passkey = judged.passkey();
                var fits =
                    passkey != null
                        && passkey.person().equals(person)
                        && passkey.isUsed()
                        && Objects.equals(judged.target(), target);
                var problem =
                    fits
                        ? whyNotCounted(connection, judged, now)
                        : Optional.of(Reason.WRONG_PASSKEY);
                if (problem.isPresent()) {
                  refuse(
                      connection,
                      HistoryEvent.CONFIRMATION_REFUSED,
                      Actor.person(person),
                      person,
                      problem.get(),
                      fromAddress,
                      now);
                  return refused;
                }
                return change.then(connection, now);
              });
        });
  }

  /** The same question as before the request, because it may have waited. */
  private void checkAgain(Connection connection, SignedIn who, Instant now) throws SQLException {
    var decision =
        gate.decide(Sessions.callerNow(connection, who, now), Action.CHANGE_OWN_PASSKEYS);
    if (decision != Decision.ALLOWED) {
      throw new RefusedException(decision);
    }
  }

  // A new passkey, in a session or with a link ----------------------------------------------------

  /** The link itself is what the person shows. */
  public PasskeyResult<NewQuestion> startAdding(WithLink link, String typedName) {
    var problem = whyWrong(TypedName.clean(typedName));
    if (problem.isPresent()) {
      return not(problem.get());
    }
    return transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          var now = clock.instant();
          var person = personAt(connection, link, now);
          return person.isEmpty()
              ? not(Problem.LINK_REFUSED)
              : askForNew(connection, link, person.get(), now);
        });
  }

  private PasskeyResult<NewQuestion> askForNew(
      Connection connection, Place place, UUID person, Instant now) throws SQLException {
    var present = PasskeyTable.of(connection, person);
    var problem = whyNotAdd(present, Accounts.hasOnlyPasskeys(connection, person));
    if (problem.isPresent()) {
      return not(problem.get());
    }
    var challenge =
        PasskeyChallenges.make(connection, place.holder(), Purpose.ADD, null, null, now);
    return new Done<>(
        new NewQuestion(
            challenge.challenge(),
            proofs.address(),
            PasskeyCheck.text(PasskeyCheck.handleOf(person)),
            Accounts.emailOf(connection, person),
            PasskeyCheck.ALGORITHMS,
            present.stream().map(one -> PasskeyCheck.text(one.credentialId())).toList(),
            challenge.length().toSeconds()));
  }

  private static Optional<Problem> whyWrong(String name) {
    if (TypedName.isMissing(name)) {
      return Optional.of(Problem.NAME_MISSING);
    }
    return name.codePointCount(0, name.length()) > LONGEST_NAME
        ? Optional.of(Problem.NAME_TOO_LONG)
        : Optional.empty();
  }

  /**
   * Keeps a new passkey, which doesn't count yet. Gives its ID.
   *
   * @param typedName the same as in the first step
   */
  public PasskeyResult<UUID> add(Place place, String typedName, NewPasskey answer) {
    var name = TypedName.clean(typedName);
    var wrong = whyWrong(name);
    if (wrong.isPresent()) {
      return not(wrong.get());
    }
    var made = proofs.made(place.holder(), answer);
    return changeAt(
        place,
        (connection, person, now) -> {
          if (made.isEmpty()) {
            return not(Problem.REFUSED);
          }
          Accounts.hold(connection, person);
          var problem =
              whyNotAdd(
                  PasskeyTable.of(connection, person),
                  Accounts.hasOnlyPasskeys(connection, person));
          if (problem.isPresent()) {
            return not(problem.get());
          }
          var id = PasskeyTable.add(connection, person, name, made.get(), now);
          if (id.isEmpty()) {
            return not(Problem.REFUSED);
          }
          history.record(connection, HistoryEvent.PASSKEY_ADDED, Actor.person(person), person);
          tell(connection, person, Template.PASSKEY_ADDED, now);
          return new Done<>(id.get());
        });
  }

  /** The question for the first use of a new passkey. */
  public PasskeyResult<Question> askForFirstUse(Place place, UUID passkey) {
    return transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          var now = clock.instant();
          var person = holdAt(connection, place, now);
          if (person.isEmpty()) {
            return not(Problem.LINK_REFUSED);
          }
          Accounts.hold(connection, person.get());
          var wanted =
              PasskeyTable.of(connection, person.get()).stream()
                  .filter(one -> one.id().equals(passkey) && !one.isUsed())
                  .toList();
          if (wanted.isEmpty()) {
            return not(Problem.NOT_FOUND);
          }
          var challenge =
              PasskeyChallenges.make(connection, place.holder(), Purpose.USE, passkey, null, now);
          return new Done<>(proofs.question(challenge, wanted));
        });
  }

  /**
   * Signs in with a new passkey for the first time. From then on it counts. With the second one,
   * the old way ends in the same transaction.
   *
   * @param endsOldWay whether the page has said that this one ends the old way. If it is otherwise,
   *     nothing happens, and the page must show the new list first
   * @return the token of the session that it opened
   */
  public PasskeyResult<String> useFirst(
      InSession place,
      UUID passkey,
      PasskeyAnswer answer,
      boolean endsOldWay,
      InetAddress address) {
    PasskeyResult<Optional<String>> blocked = not(Problem.ADDRESS_BLOCKED);
    var result =
        signIn.whileFew(
            address,
            blocked,
            addressKey -> {
              var judged = proofs.judge(place.holder(), Purpose.USE, answer);
              return signIn.decide(
                  PracticeScope.PLATFORM,
                  addressKey,
                  blocked,
                  (connection, fromAddress, now) ->
                      useFirst(connection, place, passkey, judged, endsOldWay, fromAddress, now));
            });
    return switch (result) {
      case Done<Optional<String>>(var token) -> new Done<>(token.orElseThrow());
      case Not<Optional<String>>(var problem) -> not(problem);
    };
  }

  /**
   * The same with a link. Nobody can guess one, so an address that is blocked can use it too, and
   * nothing here blocks it.
   *
   * @return the token of a session, or nothing for the first one: one passkey never lets anybody in
   */
  public PasskeyResult<Optional<String>> useFirst(
      WithLink place, UUID passkey, PasskeyAnswer answer, boolean endsOldWay) {
    var judged = proofs.judge(place.holder(), Purpose.USE, answer);
    return transactions.run(
        PracticeScope.PLATFORM,
        connection ->
            useFirst(connection, place, passkey, judged, endsOldWay, null, clock.instant()));
  }

  private PasskeyResult<Optional<String>> useFirst(
      Connection connection,
      Place place,
      UUID passkey,
      Judged judged,
      boolean endsOldWay,
      Tries fromAddress,
      Instant now)
      throws SQLException {
    var holder = holdAt(connection, place, now);
    if (holder.isEmpty()) {
      return not(Problem.LINK_REFUSED);
    }
    if (!judged.asked()) {
      return not(Problem.QUESTION_ENDED);
    }
    var person = holder.get();
    // Before the passkey, as a removal does.
    Accounts.hold(connection, person);
    var fits =
        judged.passkey() != null
            && judged.passkey().person().equals(person)
            && judged.passkey().id().equals(passkey)
            && passkey.equals(judged.target());
    var problem = fits ? judged.problem() : Reason.WRONG_PASSKEY;
    if (problem == null) {
      var present = PasskeyTable.of(connection, person);
      if (present.stream().noneMatch(one -> one.id().equals(passkey) && !one.isUsed())) {
        return not(Problem.NOT_FOUND);
      }
      if (endsOldWay != (usedOnes(present) == NEEDED - 1)) {
        return not(Problem.LIST_CHANGED);
      }
      if (count(connection, judged, now)) {
        return new Done<>(afterFirstUse(connection, place, judged.passkey(), endsOldWay, now));
      }
      problem = Reason.WRONG_PASSKEY;
    }
    refuse(
        connection,
        HistoryEvent.CONFIRMATION_REFUSED,
        Actor.person(person),
        person,
        problem,
        fromAddress,
        now);
    return not(problem == Reason.PASSKEY_WITHOUT_OWNER ? Problem.UNSUITABLE : Problem.REFUSED);
  }

  private Optional<String> afterFirstUse(
      Connection connection, Place place, Stored passkey, boolean endsOldWay, Instant now)
      throws SQLException {
    var person = passkey.person();
    recordFirstUse(connection, person);
    if (endsOldWay) {
      // Also the link, so it works once, and also this session: a new one takes its place.
      var ended = EndedSignIns.endOldWay(connection, person, now);
      Accounts.useOnlyPasskeys(connection, person);
      history.record(
          connection,
          HistoryEvent.PASSKEYS_COMPLETE,
          Actor.person(person),
          person,
          Detail.of(Detail.Name.COMPUTERS, ended.computers()),
          Detail.of(Detail.Name.SESSIONS, ended.sessions()));
    } else if (place instanceof InSession(var who)) {
      sessions.end(connection, who.session(), now);
    } else {
      return Optional.empty();
    }
    var token = startSession(connection, passkey, now);
    if (endsOldWay) {
      tell(connection, person, Template.PASSKEYS_COMPLETE, now);
    }
    return Optional.of(token);
  }

  private void recordFirstUse(Connection connection, UUID person) throws SQLException {
    history.record(connection, HistoryEvent.PASSKEY_FIRST_USED, Actor.person(person), person);
  }

  private interface ChangeAt<T> {
    PasskeyResult<T> change(Connection connection, UUID person, Instant now) throws SQLException;
  }

  private <T> PasskeyResult<T> changeAt(Place place, ChangeAt<T> change) {
    return transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          var now = clock.instant();
          var person = holdAt(connection, place, now);
          return person.isEmpty()
              ? not(Problem.LINK_REFUSED)
              : change.change(connection, person.get(), now);
        });
  }

  /** Whose passkeys these are, asked again once a reset or another change has had its turn. */
  private Optional<UUID> holdAt(Connection connection, Place place, Instant now)
      throws SQLException {
    var person = personAt(connection, place, now);
    if (person.isEmpty()) {
      return person;
    }
    EndedSignIns.hold(connection, person.get(), now);
    return personAt(connection, place, now);
  }

  /** Nothing when a link doesn't work any more. Without a session, the request is refused. */
  private Optional<UUID> personAt(Connection connection, Place place, Instant now)
      throws SQLException {
    return switch (place) {
      case InSession(var who) -> {
        checkAgain(connection, who, now);
        yield Optional.of(who.person());
      }
      case WithLink(var holder) -> personOf(connection, holder, now);
    };
  }

  private static Optional<UUID> personOf(Connection connection, byte[] holder, Instant now)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT person_id FROM core.set_up_link
            WHERE browser_hash = ? AND passkeys AND used_at IS NULL AND expires_at > ?\
            """)) {
      question.setBytes(1, holder);
      question.setObject(2, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(answer.getObject(1, UUID.class)) : Optional.empty();
      }
    }
  }

  // What the link and the private command need ----------------------------------------------------

  /**
   * A link is opened. Only this browser can go on with it, and it starts from the beginning, so two
   * browsers never make one passkey each. Gives the token that the browser must keep, or nothing
   * when the link can't be used any more.
   */
  Optional<String> open(UUID link, UUID person) {
    return transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          var now = clock.instant();
          EndedSignIns.hold(connection, person, now);
          var token = SecretToken.next();
          try (var change =
              connection.prepareStatement(
                  """
                  UPDATE core.set_up_link SET browser_hash = ?
                  WHERE id = ? AND passkeys AND used_at IS NULL AND expires_at > ?\
                  """)) {
            change.setBytes(1, SecretToken.hash(token));
            change.setObject(2, link);
            change.setObject(3, now.atOffset(ZoneOffset.UTC));
            if (change.executeUpdate() == 0) {
              return Optional.empty();
            }
          }
          Accounts.hold(connection, person);
          removeUnfinished(connection, history, person, Actor.person(person), now);
          return Optional.of(token);
        });
  }

  /** What an earlier try with a link left. The person is held, and can't sign in at this moment. */
  static void removeUnfinished(
      Connection connection, History history, UUID person, Actor actor, Instant now)
      throws SQLException {
    var removed = deleteUnfinished(connection, person);
    recordRemoval(connection, history, person, actor, removed, now);
  }

  /** How many passkeys were removed, and how many sessions ended with them. */
  record Removed(int passkeys, int sessions) {}

  /**
   * Before there are two in use, for somebody who is held. {@link #recordRemoval} follows once
   * everything else is done.
   */
  static Removed deleteUnfinished(Connection connection, UUID person) throws SQLException {
    var sessions = Sessions.openedWith(connection, person, null);
    return new Removed(PasskeyTable.deleteAll(connection, person), sessions);
  }

  /** Nothing when none was removed. */
  static void recordRemoval(
      Connection connection,
      History history,
      UUID person,
      Actor actor,
      Removed removed,
      Instant now)
      throws SQLException {
    if (removed.passkeys() == 0) {
      return;
    }
    history.record(
        connection,
        HistoryEvent.PASSKEY_REMOVED,
        actor,
        person,
        Detail.of(Detail.Name.PASSKEYS, removed.passkeys()),
        Detail.of(Detail.Name.SESSIONS, removed.sessions()));
    tell(connection, person, Template.PASSKEY_REMOVED, now);
  }

  private static void tell(Connection connection, UUID person, Template template, Instant now)
      throws SQLException {
    Outbox.tell(
        connection,
        person,
        person,
        Accounts.emailOf(connection, person),
        Wordings.letter(connection, template, Map.of()),
        now);
  }

  private static <T> PasskeyResult<T> not(Problem problem) {
    return new Not<>(problem);
  }
}
