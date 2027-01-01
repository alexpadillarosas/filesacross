package com.filesacross.core.people;

import com.filesacross.core.access.Grants;
import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.Links;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.ClosedSecret;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.RefusedException;
import com.filesacross.core.gate.Role;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.invitations.Invitations;
import com.filesacross.core.people.ResetCallResult.WrongCall;
import com.filesacross.core.practices.PhoneNumber;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.EndedSignIns;
import com.filesacross.core.signin.RunningTries;
import com.filesacross.core.signin.SetUpLinks;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Resets the sign-in of somebody in a practice: Staff by a Practice Admin of the same one, and a
 * Practice Admin by the Super Admin, after a call to the checked number of the practice. While
 * acting in the practice, the Super Admin can reset both, and the call is needed all the same. What
 * ends then is in {@link EndedSignIns}, for the private command too. The person gets a link by
 * email, and nobody else does.
 */
@ApplicationScoped
public class SignInResets {

  /**
   * What the page showed, so that a repeat or a second window sends nothing more.
   *
   * @param timesSent how many links the person ever got
   * @param open whether a reset waited for the person to set up the sign-in again
   */
  public record Seen(int timesSent, boolean open) {}

  /**
   * @param ofThePractice whether it was asked for in the list of the practice, by its Practice
   *     Admin or by the Super Admin who acts in it. It never says whether a call is needed
   */
  private record Resetter(SignedIn who, PracticeScope scope, boolean ofThePractice) {
    /** Whether it is somebody of the practice, and not the Super Admin. */
    boolean isOfPractice() {
      return ofThePractice && !who.isHelping();
    }

    Action action() {
      return ofThePractice ? Action.RESET_STAFF : Action.RESET_PRACTICE_ADMIN;
    }
  }

  /**
   * @param resetAt null when no reset is open
   */
  private record Member(Role role, String email, Instant resetAt, int timesSent) {}

  /**
   * @param usedAt when it served its reset, or null
   */
  private record Call(String phone, Instant expiresAt, Instant usedAt) {}

  /** What is prepared before the transaction, because encryption may call another service. */
  private record NewLink(String token, ClosedSecret closed) {}

  private static final Duration DAY = Duration.ofDays(1);

  /** One at a time for each practice, so that many at once leave places for the others. */
  private final RunningTries<PracticeScope> running = new RunningTries<>(1);

  private final Transactions transactions;
  private final Invitations people;
  private final Grants grants;
  private final Outbox outbox;
  private final Links links;
  private final History history;
  private final Clock clock;

  public SignInResets(
      Transactions transactions,
      Invitations people,
      Grants grants,
      Outbox outbox,
      Links links,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.people = people;
    this.grants = grants;
    this.outbox = outbox;
    this.links = links;
    this.history = history;
    this.clock = clock;
  }

  /** Before the Super Admin resets a Practice Admin. Nothing when there is nobody like that. */
  public Optional<ResetOverview> find(SignedIn superAdmin, UUID practice, UUID person) {
    return scopeOf(superAdmin, practice)
        .flatMap(scope ->
            transactions.run(
                scope,
                connection -> {
                  var member = findPracticeAdmin(connection, superAdmin, person);
                  return member.isEmpty()
                      ? Optional.empty()
                      : Optional.of(overview(connection, person, member.get()));
                }));
  }

  /**
   * The Super Admin called the practice, and somebody there said that this person needs the reset.
   * It serves one reset of this person, for a short time.
   */
  public ResetCallResult recordCall(
      SignedIn superAdmin, UUID practice, UUID person, String typedNumber, boolean confirmed) {
    var number = PhoneNumber.of(typedNumber).map(PhoneNumber::digits);
    var scope = scopeOf(superAdmin, practice);
    if (scope.isEmpty()) {
      return new ResetCallResult.NotFound();
    }
    return transactions.run(
        scope.get(),
        connection -> {
          PracticeLock.hold(connection, clock, superAdmin, Action.RECORD_RESET_CALL);
          var member = findPracticeAdmin(connection, superAdmin, person);
          if (member.isEmpty()) {
            return new ResetCallResult.NotFound();
          }
          var checked = checkedPhone(connection);
          if (checked == null) {
            return new ResetCallResult.NumberNotChecked();
          }
          var wrong = new ArrayList<WrongCall>();
          if (number.isEmpty()) {
            wrong.add(WrongCall.NUMBER_WRONG);
          } else if (!number.get().equals(checked)) {
            wrong.add(WrongCall.NUMBER_DIFFERENT);
          }
          if (!confirmed) {
            wrong.add(WrongCall.NOT_CONFIRMED);
          }
          if (!wrong.isEmpty()) {
            return new ResetCallResult.Wrong(List.copyOf(wrong));
          }
          var now = clock.instant();
          if (usableCall(connection, person, member.get(), now).isEmpty()) {
            storeCall(connection, person, superAdmin.person(), checked, now);
            history.record(
                connection,
                HistoryEvent.RESET_CALL_RECORDED,
                superAdmin.actor(),
                person,
                Detail.changed(Detail.OfCheck.NUMBER_CALLED, null, checked));
          }
          return new ResetCallResult.Done(overview(connection, person, member.get()));
        });
  }

  /** A Practice Admin, by the Super Admin. */
  public ResetResult reset(SignedIn superAdmin, UUID practice, UUID person, Seen seen) {
    return scopeOf(superAdmin, practice)
        .map(scope -> prepareAndReset(new Resetter(superAdmin, scope, false), person, seen))
        .orElseGet(ResetResult.NotFound::new);
  }

  /** Staff, by a Practice Admin. Somebody of another practice is not found. */
  public ResetResult reset(PracticeScope own, SignedIn practiceAdmin, UUID person, Seen seen) {
    // The places for encryption are few, and signing in needs them too.
    return running.run(
        own, () -> prepareAndReset(new Resetter(practiceAdmin, own, true), person, seen));
  }

  /**
   * Prepares a link only when everything else is right. Meanwhile something can change, so with the
   * link everything is checked again.
   */
  private ResetResult prepareAndReset(Resetter by, UUID person, Seen seen) {
    var withoutLink = held(by, person, seen, null);
    if (withoutLink != null) {
      return withoutLink;
    }
    var token = SetUpLinks.newToken();
    return held(by, person, seen, new NewLink(token, outbox.close(links.toSetUpAgain(token))));
  }

  private ResetResult held(Resetter by, UUID person, Seen seen, NewLink link) {
    return transactions.run(
        by.scope(),
        connection -> {
          PracticeLock.hold(connection, clock, by.who(), by.action());
          return reset(connection, by, person, seen, link);
        });
  }

  /**
   * @param link null when none is prepared yet
   * @return null when it needs one. Nothing has changed then
   */
  private ResetResult reset(
      Connection connection, Resetter by, UUID person, Seen seen, NewLink link)
      throws SQLException {
    var found =
        by.ofThePractice()
            ? find(connection, by.who(), person)
            : findPracticeAdmin(connection, by.who(), person);
    if (found.isEmpty()) {
      return new ResetResult.NotFound();
    }
    // Whoever asks, and in whichever list. Only the Super Admin comes this far with one.
    var needsCall = people.person(connection, person).resetNeedsCall();
    var now = clock.instant();
    // A new set-up can finish at this moment. Only then it is sure whether a reset is still open.
    EndedSignIns.hold(connection, person, now);
    var before = read(connection, person).orElseThrow();
    var isOpen = before.resetAt() != null;
    if (before.timesSent() != seen.timesSent() || seen.open() && !isOpen) {
      return new ResetResult.Done(people.person(connection, person));
    }
    // Another one to the same address makes no sense. A new reset can only follow a set-up, and
    // then the address had worked.
    var shown = people.person(connection, person).emailState();
    if (isOpen && shown != null && shown.isHopeless()) {
      return new ResetResult.AddressHopeless();
    }
    if (needsCall) {
      if (checkedPhone(connection) == null) {
        return new ResetResult.NumberNotChecked();
      }
      if (usableCall(connection, person, before, now).isEmpty()) {
        return new ResetResult.CallNeeded();
      }
    }
    var wait = waitUntil(connection, by, person, now);
    if (wait.isPresent()) {
      return new ResetResult.Limit(wait.get());
    }
    if (link == null) {
      return null;
    }
    if (!isOpen) {
      // Whoever had the sign-in could have sent them, to bring in somebody else.
      people.cancelAllBy(connection, person, by.who().actor());
    }
    var ended = EndedSignIns.reset(connection, person, isOpen ? before.resetAt() : now, now);
    grants.endAllBy(connection, person, by.who().actor());
    // As the invitations: they can have gone to an address of somebody else.
    for (var subject : grants.endEmailedBy(connection, person, by.who().actor())) {
      outbox.removeWaiting(connection, Subject.formToSign(subject));
    }
    if (needsCall) {
      useCall(connection, person, now);
    }
    addLinkAndEmail(connection, person, before.email(), link, now);
    var actor = by.who().actor();
    if (isOpen) {
      history.record(connection, HistoryEvent.RESET_LINK_SENT_AGAIN, actor, person);
    } else {
      history.record(
          connection,
          HistoryEvent.SIGN_IN_RESET,
          actor,
          person,
          Detail.of(Detail.Name.COMPUTERS, ended.computers()),
          Detail.of(Detail.Name.SESSIONS, ended.sessions()));
      tellPracticeAdmins(connection, by, person, before.role(), now);
    }
    return new ResetResult.Done(people.person(connection, person));
  }

  /**
   * Whoever may do this depends on the role of the person: another Practice Admin can't reset one,
   * and the Super Admin resets Staff only while acting in the practice. Somebody who was made Staff
   * a short time ago still counts as a Practice Admin.
   */
  private Optional<Member> find(Connection connection, SignedIn who, UUID person)
      throws SQLException {
    var member = read(connection, person);
    if (member.isPresent()) {
      PracticeLock.check(
          connection,
          clock,
          who,
          people.person(connection, person).resetNeedsCall()
              ? Action.RESET_PRACTICE_ADMIN
              : Action.RESET_STAFF);
    }
    return member;
  }

  /** For the page of the Super Admin, which is never about anybody else. */
  private Optional<Member> findPracticeAdmin(Connection connection, SignedIn who, UUID person)
      throws SQLException {
    var member = find(connection, who, person);
    if (member.isPresent() && !people.person(connection, person).resetNeedsCall()) {
      throw new RefusedException(Decision.NOT_ALLOWED);
    }
    return member;
  }

  /** Nothing for somebody who was removed, or who isn't of this practice. */
  private static Optional<Member> read(Connection connection, UUID person) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT role, email, reset_at, reset_links FROM core.person
            WHERE id = ? AND practice_id = (SELECT id FROM core.practice) AND removed_at IS NULL\
            """)) {
      question.setObject(1, person);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Member(
                    Role.valueOf(answer.getString(1)),
                    answer.getString(2),
                    instant(answer.getObject(3, OffsetDateTime.class)),
                    answer.getInt(4)))
            : Optional.empty();
      }
    }
  }

  private static Instant instant(OffsetDateTime time) {
    return time == null ? null : time.toInstant();
  }

  private ResetOverview overview(Connection connection, UUID person, Member member)
      throws SQLException {
    return new ResetOverview(
        Identities.standing(connection).now().name(),
        people.person(connection, person),
        checkedPhone(connection),
        isPhoneChanged(connection),
        usableCall(connection, person, member, clock.instant()).map(Call::expiresAt).orElse(null));
  }

  /** Null when there never was one. A number that somebody changed since doesn't count. */
  private static String checkedPhone(Connection connection) throws SQLException {
    var last = Identities.standing(connection).lastChecked();
    return last == null ? null : last.identity().phone();
  }

  /** Whether the practice has another number now, which nobody has checked. */
  private static boolean isPhoneChanged(Connection connection) throws SQLException {
    var checked = checkedPhone(connection);
    return checked != null && !checked.equals(Identities.standing(connection).now().phone());
  }

  /** One that isn't too old, was to the number that is the checked one now, and is unused. */
  private static Optional<Call> usableCall(
      Connection connection, UUID person, Member member, Instant now) throws SQLException {
    var phone = checkedPhone(connection);
    return callAbout(connection, person)
        .filter(call -> call.expiresAt().isAfter(now) && call.phone().equals(phone))
        .filter(call ->
            // The link of the reset that it served can be sent again.
            call.usedAt() == null
                || member.resetAt() != null && !call.usedAt().isBefore(member.resetAt()));
  }

  private static Optional<Call> callAbout(Connection connection, UUID person) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT phone, expires_at, used_at FROM core.reset_call WHERE person_id = ?")) {
      question.setObject(1, person);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Call(
                    answer.getString(1),
                    instant(answer.getObject(2, OffsetDateTime.class)),
                    instant(answer.getObject(3, OffsetDateTime.class))))
            : Optional.empty();
      }
    }
  }

  private static void storeCall(
      Connection connection, UUID person, UUID by, String phone, Instant now) throws SQLException {
    var end = now.plus(SettingValues.time(connection, Setting.RESET_CALL));
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.reset_call (person_id, phone, called_by, called_at, expires_at)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (person_id) DO UPDATE SET phone = excluded.phone,
              called_by = excluded.called_by, called_at = excluded.called_at,
              expires_at = excluded.expires_at, used_at = NULL\
            """)) {
      change.setObject(1, person);
      change.setString(2, phone);
      change.setObject(3, by);
      change.setObject(4, now.atOffset(ZoneOffset.UTC));
      change.setObject(5, end.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  private static void useCall(Connection connection, UUID person, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE core.reset_call SET used_at = ? WHERE person_id = ? AND used_at IS NULL")) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, person);
      change.executeUpdate();
    }
  }

  /**
   * Nothing when another link can be sent now, or else the moment when it can. It counts in the
   * History, which nobody can change. The links of the Super Admin are counted apart, so that a
   * practice can't use them up.
   */
  private static Optional<Instant> waitUntil(
      Connection connection, Resetter by, UUID person, Instant now) throws SQLException {
    var forPerson =
        waitUntil(
            connection,
            // In this transaction only the people of the practice can be seen.
            "h.subject_id = ? AND %s EXISTS (SELECT FROM core.person p WHERE p.id = h.actor_id)"
                .formatted(by.isOfPractice() ? "" : "NOT"),
            person,
            Setting.RESET_LINKS_PER_PERSON,
            now);
    // In whichever list. A reset after a call counts too, so that this isn't a way round the limit.
    if (forPerson.isEmpty() && by.who().isHelping()) {
      return waitUntil(
          connection,
          "h.actor_kind = 'SUPPORT' AND h.actor_id = ?",
          by.who().person(),
          Setting.RESET_LINKS_PER_PRACTICE,
          now);
    }
    if (forPerson.isPresent() || !by.ofThePractice()) {
      return forPerson;
    }
    return waitUntil(
        connection,
        // Everybody of the same practice as this one.
        "h.actor_id IN (SELECT p.id FROM core.person p JOIN core.person me USING (practice_id) WHERE me.id = ?)",
        by.who().person(),
        Setting.RESET_LINKS_PER_PRACTICE,
        now);
  }

  private static Optional<Instant> waitUntil(
      Connection connection, String whose, UUID id, Setting limit, Instant now)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT h.happened_at FROM core.history h
            WHERE h.happened_at > ? AND h.type IN (?, ?) AND %s
            ORDER BY h.happened_at DESC OFFSET ? LIMIT 1\
            """
                .formatted(whose))) {
      question.setObject(1, now.minus(DAY).atOffset(ZoneOffset.UTC));
      question.setString(2, HistoryEvent.SIGN_IN_RESET.name());
      question.setString(3, HistoryEvent.RESET_LINK_SENT_AGAIN.name());
      question.setObject(4, id);
      question.setInt(5, SettingValues.count(connection, limit) - 1);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(answer.getObject(1, OffsetDateTime.class).toInstant().plus(DAY))
            : Optional.empty();
      }
    }
  }

  private void addLinkAndEmail(
      Connection connection, UUID person, String email, NewLink link, Instant now)
      throws SQLException {
    var length = SettingValues.time(connection, Setting.RESET_LINK);
    var end = now.plus(length);
    SetUpLinks.addForPerson(connection, person, link.token(), now, end);
    outbox.add(
        connection,
        Subject.signInReset(person),
        Wordings.letter(
            connection,
            Template.SIGN_IN_RESET,
            Map.of(
                Field.PRACTICE_NAME,
                Identities.nameForEmails(connection),
                Field.HOURS,
                Letter.hours(length.toHours()))),
        email,
        link.closed(),
        end);
  }

  /** Also whoever did it, who then notices when somebody else uses that sign-in. */
  private static void tellPracticeAdmins(
      Connection connection, Resetter by, UUID person, Role role, Instant now) throws SQLException {
    var letter =
        Wordings.letter(
            connection,
            Template.COLLEAGUE_RESET,
            Map.of(
                Field.ROLE,
                Letter.role(role),
                Field.RESET_BY,
                Letter.resetBy(by.isOfPractice() ? Role.PRACTICE_ADMIN : Role.SUPER_ADMIN),
                Field.PRACTICE_NAME,
                Identities.nameForEmails(connection)));
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, email FROM core.person
            WHERE practice_id = (SELECT id FROM core.practice) AND role = 'PRACTICE_ADMIN'
              AND removed_at IS NULL AND id <> ?
            ORDER BY id\
            """)) {
      question.setObject(1, person);
      try (var answer = question.executeQuery()) {
        while (answer.next()) {
          Outbox.tell(
              connection,
              person,
              answer.getObject(1, UUID.class),
              answer.getString(2),
              letter,
              now);
        }
      }
    }
  }

  /** Whoever acts in a practice sees only that one, and the gate asks which one it is. */
  private Optional<PracticeScope> scopeOf(SignedIn who, UUID practice) {
    if (who.isHelping()) {
      return Optional.of(PracticeScope.helping(practice));
    }
    return transactions.run(
        PracticeScope.NONE, connection -> Lookups.practice(connection, practice));
  }
}
