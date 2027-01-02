package com.filesacross.core.invitations;

import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.Links;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.ClosedSecret;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Role;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.invitations.InvitationResult.WrongField;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.EmailAddress;
import com.filesacross.core.signin.RunningTries;
import com.filesacross.core.signin.SetUpLinks;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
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
import java.util.function.Supplier;

/**
 * The people of a practice, and those who are invited. The gate has already said that this is
 * allowed. For the Super Admin, each transaction works for the practice that a lookup found for the
 * ID. For a Practice Admin it is the one of the session.
 */
@ApplicationScoped
public class Invitations {

  public enum InvitationState {
    JOINED,
    /** Joined, and reset since. For the person to use the link, whatever happened to its email. */
    RESET,
    /** The same, and the link is too old. */
    RESET_EXPIRED,
    /** For the person to use the link, whatever happened to the email. */
    WAITING,
    /** The link is too old. */
    EXPIRED
  }

  /**
   * @param id the same before and after joining
   * @param emailState of the invitation, or of an open reset. Null when nothing is left of the
   *     email
   * @param timesSent how often the invitation was sent, or every link after a reset
   * @param resetNeedsCall whether only the Super Admin can reset this person, after a call: a
   *     Practice Admin, also one who was made Staff a short time ago
   */
  public record Person(
      UUID id,
      String name,
      String email,
      Role role,
      InvitationState state,
      EmailState emailState,
      int timesSent,
      boolean resetNeedsCall) {}

  /** A practice with everybody in it, by name. */
  public record People(UUID practice, String practiceName, List<Person> people) {}

  /**
   * A form as it was typed. The texts can be null.
   *
   * @param form the same each time that this form is sent
   * @param role one of a practice, or null
   */
  public record NewInvitation(UUID form, String name, String email, Role role) {}

  /**
   * Who invites.
   *
   * @param ofThePractice for a Practice Admin, and for the Super Admin who acts in the practice.
   *     Both have the same rules
   */
  private record Inviter(SignedIn who, PracticeScope scope, boolean ofThePractice) {

    Actor actor() {
      return who.actor();
    }

    /** The rule of the gate for this one. */
    Action allowed(Action forPracticeAdmin, Action forSuperAdmin) {
      return ofThePractice ? forPracticeAdmin : forSuperAdmin;
    }

    /** Null for the Super Admin, who belongs to no practice, also while acting in one. */
    UUID idInPractice() {
      return ofThePractice && !who.isHelping() ? who.person() : null;
    }
  }

  /** What is prepared before the transaction, because encryption may call another service. */
  private record NewLink(String token, ClosedSecret closed) {}

  private static final Duration DAY = Duration.ofDays(1);

  /**
   * How long somebody who was made Staff still counts as a Practice Admin for a reset. Otherwise
   * another Practice Admin could change the role, reset them, and change it back.
   */
  private static final Duration STILL_PRACTICE_ADMIN = Duration.ofDays(7);

  /** One at a time for each practice, so that many at once leave places for the others. */
  private final RunningTries<PracticeScope> running = new RunningTries<>(1);

  private final Transactions transactions;
  private final Outbox outbox;
  private final Links links;
  private final History history;
  private final Clock clock;

  public Invitations(
      Transactions transactions, Outbox outbox, Links links, History history, Clock clock) {
    this.transactions = transactions;
    this.outbox = outbox;
    this.links = links;
    this.history = history;
    this.clock = clock;
  }

  /** Nothing when there is no such practice. */
  public Optional<People> people(UUID practice) {
    return scopeOfPractice(practice)
        .map(scope ->
            transactions.run(
                scope,
                connection -> new People(practice, practiceName(connection), list(connection))));
  }

  /** Those of the practice of the session. */
  public List<Person> people(PracticeScope own) {
    return transactions.run(own, this::list);
  }

  /** By the Super Admin. */
  public InvitationResult invite(SignedIn superAdmin, UUID practice, NewInvitation typed) {
    return invite(
        typed, () -> scopeOfPractice(practice).map(scope -> new Inviter(superAdmin, scope, false)));
  }

  /** By a Practice Admin, to the practice of the session. */
  public InvitationResult invite(PracticeScope own, SignedIn practiceAdmin, NewInvitation typed) {
    return invite(typed, () -> Optional.of(new Inviter(practiceAdmin, own, true)));
  }

  /** The invitation, its link and its email are added together, or not at all. */
  private InvitationResult invite(NewInvitation typed, Supplier<Optional<Inviter>> find) {
    var wrong = new ArrayList<WrongField>();
    var name = TypedName.clean(typed.name());
    if (TypedName.isMissing(name)) {
      wrong.add(WrongField.NAME_MISSING);
    } else if (TypedName.isTooLong(name)) {
      wrong.add(WrongField.NAME_TOO_LONG);
    }
    var email = EmailAddress.of(typed.email());
    if (email.isEmpty()) {
      wrong.add(WrongField.EMAIL_WRONG);
    }
    if (typed.role() == null) {
      wrong.add(WrongField.ROLE_MISSING);
    }
    if (!wrong.isEmpty()) {
      return new InvitationResult.Wrong(List.copyOf(wrong));
    }
    var inviter = find.get();
    if (inviter.isEmpty()) {
      return new InvitationResult.NotFound();
    }
    var clean = new NewInvitation(typed.form(), name, email.get().value(), typed.role());
    return withLink(
        inviter.get(),
        Action.INVITE_TO_OWN_PRACTICE,
        Action.INVITE_PRACTICE_ADMIN,
        (connection, link) -> invite(connection, inviter.get(), clean, link));
  }

  private InvitationResult invite(
      Connection connection, Inviter inviter, NewInvitation wanted, NewLink link)
      throws SQLException {
    var now = clock.instant();
    var earlier = ofForm(connection, wanted.form());
    if (earlier.isPresent()) {
      return sameAs(connection, earlier.get(), wanted);
    }
    var refused = refuse(connection, inviter, null, wanted.email(), now);
    if (refused != null) {
      return refused;
    }
    if (link == null) {
      return null;
    }
    var id = Ids.next(now);
    var length = SettingValues.time(connection, Setting.INVITATION);
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.invitation (id, form_id, name, email, role, invited_by, sent_at,
              expires_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, id);
      change.setObject(2, wanted.form());
      change.setString(3, wanted.name());
      change.setString(4, wanted.email());
      change.setString(5, wanted.role().name());
      change.setObject(6, inviter.idInPractice(), Types.OTHER);
      change.setObject(7, now.atOffset(ZoneOffset.UTC));
      change.setObject(8, now.plus(length).atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
    addLinkAndEmail(connection, id, link, now);
    history.record(
        connection,
        HistoryEvent.INVITATION_SENT,
        inviter.actor(),
        id,
        Detail.of(Detail.Name.ROLE, wanted.role()),
        Detail.changed(Detail.OfInvitation.EMAIL, null, wanted.email()));
    return new InvitationResult.Sent(person(connection, id));
  }

  /** By the Super Admin, in any practice. */
  public InvitationResult sendAgain(
      SignedIn superAdmin, UUID invitation, String typedEmail, int timesSent) {
    return sendAgain(
        invitation,
        typedEmail,
        timesSent,
        () -> scopeOfInvitation(invitation).map(scope -> new Inviter(superAdmin, scope, false)));
  }

  /** By a Practice Admin. One of another practice is not found. */
  public InvitationResult sendAgain(
      PracticeScope own,
      SignedIn practiceAdmin,
      UUID invitation,
      String typedEmail,
      int timesSent) {
    return sendAgain(
        invitation,
        typedEmail,
        timesSent,
        () -> Optional.of(new Inviter(practiceAdmin, own, true)));
  }

  /**
   * With a new link and the whole time again. The link before stops working at once.
   *
   * @param timesSent as the person saw it. When it was sent again since, by a try whose answer was
   *     lost or in another window, nothing more is sent
   */
  private InvitationResult sendAgain(
      UUID invitation, String typedEmail, int timesSent, Supplier<Optional<Inviter>> find) {
    var email = EmailAddress.of(typedEmail);
    if (email.isEmpty()) {
      return new InvitationResult.EmailWrong();
    }
    var inviter = find.get();
    if (inviter.isEmpty()) {
      return new InvitationResult.NotFound();
    }
    var address = email.get().value();
    return withLink(
        inviter.get(),
        Action.SEND_OWN_INVITATION_AGAIN,
        Action.SEND_INVITATION_AGAIN,
        (connection, link) ->
            sendAgain(connection, inviter.get(), invitation, address, timesSent, link));
  }

  private InvitationResult sendAgain(
      Connection connection,
      Inviter inviter,
      UUID invitation,
      String address,
      int timesSent,
      NewLink link)
      throws SQLException {
    var now = clock.instant();
    if (stateOf(connection, invitation) == null) {
      return new InvitationResult.NotFound();
    }
    var before = openInvitation(connection, invitation);
    if (before.isEmpty()) {
      return new InvitationResult.Ended();
    }
    if (before.get().timesSent() != timesSent) {
      return before.get().email().equals(address)
          ? new InvitationResult.Sent(before.get())
          : new InvitationResult.FormUsed();
    }
    var refused = refuse(connection, inviter, invitation, address, now);
    if (refused != null) {
      return refused;
    }
    if (link == null) {
      return null;
    }
    SetUpLinks.end(connection, invitation, now);
    var length = SettingValues.time(connection, Setting.INVITATION);
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.invitation SET email = ?, sent_at = ?, expires_at = ?,
              invited_by = CASE WHEN ? THEN invited_by ELSE ? END, times_sent = times_sent + 1
            WHERE id = ? AND state = 'OPEN'\
            """)) {
      change.setString(1, address);
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      change.setObject(3, now.plus(length).atOffset(ZoneOffset.UTC));
      // Whoever helps doesn't take it over. It is still cancelled when that person leaves.
      change.setBoolean(4, inviter.who().isHelping());
      change.setObject(5, inviter.idInPractice(), Types.OTHER);
      change.setObject(6, invitation);
      if (change.executeUpdate() == 0) {
        // The person joined while this waited for the link.
        return new InvitationResult.Ended();
      }
    }
    Outbox.remove(connection, Subject.invitation(invitation));
    addLinkAndEmail(connection, invitation, link, now);
    if (!before.get().email().equals(address)) {
      history.record(
          connection,
          HistoryEvent.EMAIL_CHANGED,
          inviter.actor(),
          invitation,
          Detail.changed(Detail.OfInvitation.EMAIL, before.get().email(), address));
    }
    history.record(connection, HistoryEvent.INVITATION_SENT_AGAIN, inviter.actor(), invitation);
    return new InvitationResult.Sent(person(connection, invitation));
  }

  public enum Cancelled {
    /** Now or before. */
    DONE,
    NOT_FOUND,
    /** Too late: the person belongs to the practice. */
    JOINED
  }

  /** By the Super Admin, in any practice. */
  public Cancelled cancel(SignedIn superAdmin, UUID invitation) {
    return scopeOfInvitation(invitation)
        .map(scope -> cancel(new Inviter(superAdmin, scope, false), invitation))
        .orElse(Cancelled.NOT_FOUND);
  }

  /** By a Practice Admin. One of another practice is not found. */
  public Cancelled cancel(PracticeScope own, SignedIn practiceAdmin, UUID invitation) {
    return cancel(new Inviter(practiceAdmin, own, true), invitation);
  }

  private Cancelled cancel(Inviter inviter, UUID invitation) {
    return transactions.run(
        inviter.scope(),
        connection -> {
          PracticeLock.hold(
              connection,
              clock,
              inviter.who(),
              inviter.allowed(Action.CANCEL_OWN_INVITATION, Action.CANCEL_INVITATION));
          if (cancelOpen(connection, invitation, inviter.actor())) {
            return Cancelled.DONE;
          }
          return switch (stateOf(connection, invitation)) {
            case null -> Cancelled.NOT_FOUND;
            case "JOINED" -> Cancelled.JOINED;
            default -> Cancelled.DONE;
          };
        });
  }

  /**
   * Everything that somebody sent and nobody has used, because that person leaves or may not invite
   * any more. The practice is held.
   */
  public void cancelAllBy(Connection connection, UUID inviter, Actor actor) throws SQLException {
    var open = new ArrayList<UUID>();
    try (var question =
        connection.prepareStatement(
            "SELECT id FROM core.invitation WHERE invited_by = ? AND state = 'OPEN' ORDER BY id")) {
      question.setObject(1, inviter);
      try (var answer = question.executeQuery()) {
        while (answer.next()) {
          open.add(answer.getObject(1, UUID.class));
        }
      }
    }
    for (var invitation : open) {
      cancelOpen(connection, invitation, actor);
    }
  }

  /**
   * The link stops working at once, and an email that still waits isn't sent. False when it ended
   * before.
   */
  private boolean cancelOpen(Connection connection, UUID invitation, Actor actor)
      throws SQLException {
    SetUpLinks.end(connection, invitation, clock.instant());
    try (var change =
        connection.prepareStatement(
            "UPDATE core.invitation SET state = 'CANCELLED' WHERE id = ? AND state = 'OPEN'")) {
      change.setObject(1, invitation);
      if (change.executeUpdate() == 0) {
        return false;
      }
    }
    Outbox.remove(connection, Subject.invitation(invitation));
    history.record(connection, HistoryEvent.INVITATION_CANCELLED, actor, invitation);
    return true;
  }

  /** What to do in a transaction that holds the practice. */
  private interface Change {

    /**
     * @param link null when none is prepared yet
     * @return null when it needs one. Nothing has changed then
     */
    InvitationResult apply(Connection connection, NewLink link) throws SQLException;
  }

  /**
   * Prepares a link only when everything else is right, because encryption may call another
   * service. Meanwhile something can change, so with the link everything is checked again.
   */
  private InvitationResult withLink(
      Inviter inviter, Action ofThePractice, Action ofTheSuperAdmin, Change change) {
    var action = inviter.allowed(ofThePractice, ofTheSuperAdmin);
    // The places for encryption are few, and signing in needs them too.
    return inviter.ofThePractice()
        ? running.run(inviter.scope(), () -> prepareAndApply(inviter, action, change))
        : prepareAndApply(inviter, action, change);
  }

  private InvitationResult prepareAndApply(Inviter inviter, Action action, Change change) {
    var withoutLink = held(inviter, action, connection -> change.apply(connection, null));
    if (withoutLink != null) {
      return withoutLink;
    }
    var token = SetUpLinks.newToken();
    var link = new NewLink(token, outbox.close(links.toJoin(token)));
    return held(inviter, action, connection -> change.apply(connection, link));
  }

  private <T> T held(Inviter inviter, Action action, Transactions.Work<T> work) {
    return transactions.run(
        inviter.scope(),
        connection -> {
          PracticeLock.hold(connection, clock, inviter.who(), action);
          onlyOneAtATime(connection);
          return work.run(connection);
        });
  }

  private Optional<PracticeScope> scopeOfPractice(UUID practice) {
    return transactions.run(
        PracticeScope.NONE, connection -> Lookups.practice(connection, practice));
  }

  private Optional<PracticeScope> scopeOfInvitation(UUID invitation) {
    return transactions.run(
        PracticeScope.NONE, connection -> Lookups.invitation(connection, invitation));
  }

  /**
   * So that two invitations at the same moment, in any practice, can't both find an address free.
   */
  private static void onlyOneAtATime(Connection connection) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT pg_advisory_xact_lock(hashtext('filesacross invitation'))")) {
      question.execute();
    }
  }

  /**
   * Null when an email can be sent to this address. The limit comes first, so that nobody can try
   * addresses without end.
   *
   * @param invitation the one that is sent again, or null for a new one
   */
  private InvitationResult refuse(
      Connection connection, Inviter inviter, UUID invitation, String email, Instant now)
      throws SQLException {
    if (inviter.ofThePractice()) {
      var wait = waitUntil(connection, inviter, now);
      if (wait.isPresent()) {
        return new InvitationResult.Limit(wait.get());
      }
    }
    if (isTaken(connection, email, invitation, now)) {
      history.record(connection, HistoryEvent.INVITATION_REFUSED, inviter.actor(), invitation);
      return new InvitationResult.EmailTaken();
    }
    return null;
  }

  /**
   * Nothing when the practice can send another email now, or else the moment when it can. It counts
   * in the History, which stays when an invitation is cancelled or a person is removed. What the
   * Super Admin sends while acting in the practice is counted apart, so that neither can use up the
   * emails of the other.
   */
  private static Optional<Instant> waitUntil(Connection connection, Inviter inviter, Instant now)
      throws SQLException {
    var limit = SettingValues.count(connection, Setting.INVITATION_EMAILS_PER_DAY);
    try (var question =
        connection.prepareStatement(
            """
            SELECT h.happened_at FROM core.history h
            LEFT JOIN core.person p ON p.id = h.actor_id AND p.practice_id = h.practice_id
            WHERE h.happened_at > ? AND h.type IN (?, ?, ?) AND %s
            ORDER BY h.happened_at DESC OFFSET ? LIMIT 1\
            """
                .formatted(
                    inviter.who().isHelping() ? "h.actor_kind = 'SUPPORT'" : "p.id IS NOT NULL"))) {
      question.setObject(1, now.minus(DAY).atOffset(ZoneOffset.UTC));
      question.setString(2, HistoryEvent.INVITATION_SENT.name());
      question.setString(3, HistoryEvent.INVITATION_SENT_AGAIN.name());
      question.setString(4, HistoryEvent.INVITATION_REFUSED.name());
      question.setInt(5, limit - 1);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(answer.getObject(1, OffsetDateTime.class).toInstant().plus(DAY))
            : Optional.empty();
      }
    }
  }

  /** One email address belongs to one practice. */
  private static boolean isTaken(
      Connection connection, String email, UUID exceptInvitation, Instant now) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT 1 FROM core.find_person(?)
            UNION ALL
            SELECT 1 FROM core.find_open_invitations(?, ?) WHERE found_id IS DISTINCT FROM ?\
            """)) {
      question.setString(1, email);
      question.setString(2, email);
      question.setObject(3, now.atOffset(ZoneOffset.UTC));
      question.setObject(4, exceptInvitation, java.sql.Types.OTHER);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  private static Optional<UUID> ofForm(Connection connection, UUID form) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT id FROM core.invitation WHERE form_id = ?")) {
      question.setObject(1, form);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(answer.getObject(1, UUID.class)) : Optional.empty();
      }
    }
  }

  /** The answer to a form that was sent before. */
  private InvitationResult sameAs(Connection connection, UUID invitation, NewInvitation wanted)
      throws SQLException {
    return list(connection).stream()
        .filter(person -> person.id().equals(invitation))
        .filter(person ->
            person.name().equals(wanted.name())
                && person.email().equals(wanted.email())
                && person.role() == wanted.role())
        .findFirst()
        .<InvitationResult>map(InvitationResult.Sent::new)
        .orElseGet(InvitationResult.FormUsed::new);
  }

  /**
   * Nothing when the invitation has ended. One question, because the person can join between two,
   * and has the same ID then.
   */
  private Optional<Person> openInvitation(Connection connection, UUID invitation)
      throws SQLException {
    return list(connection).stream()
        .filter(person -> person.id().equals(invitation))
        .filter(person ->
            person.state() == InvitationState.WAITING || person.state() == InvitationState.EXPIRED)
        .findFirst();
  }

  /** Null when this practice has no such invitation. */
  private static String stateOf(Connection connection, UUID invitation) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT state FROM core.invitation WHERE id = ?")) {
      question.setObject(1, invitation);
      try (var answer = question.executeQuery()) {
        return answer.next() ? answer.getString(1) : null;
      }
    }
  }

  /** For the invitation as it is stored now. */
  private void addLinkAndEmail(Connection connection, UUID invitation, NewLink link, Instant now)
      throws SQLException {
    var length = SettingValues.time(connection, Setting.INVITATION);
    var end = now.plus(length);
    var person = person(connection, invitation);
    SetUpLinks.addForInvitation(connection, invitation, link.token(), now, end);
    outbox.add(
        connection,
        Subject.invitation(invitation),
        Wordings.letter(
            connection,
            Template.INVITATION,
            Map.of(
                Field.ROLE,
                Letter.role(person.role()),
                Field.PRACTICE_NAME,
                Identities.nameForEmails(connection),
                Field.DAYS,
                Letter.days(length.toDays()))),
        person.email(),
        link.closed(),
        end);
  }

  private static String practiceName(Connection connection) throws SQLException {
    try (var question = connection.prepareStatement("SELECT name FROM core.practice");
        var answer = question.executeQuery()) {
      answer.next();
      return answer.getString(1);
    }
  }

  /** One of this practice, or somebody who is invited. */
  public Person person(Connection connection, UUID id) throws SQLException {
    return list(connection).stream()
        .filter(person -> person.id().equals(id))
        .findFirst()
        .orElseThrow();
  }

  /** Everybody of this practice, and every open invitation. */
  private List<Person> list(Connection connection) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT p.id, p.name, p.email, p.role,
              CASE WHEN p.reset_at IS NULL THEN 'JOINED'
                WHEN EXISTS (SELECT FROM core.set_up_link l
                  WHERE l.person_id = p.id AND l.used_at IS NULL AND l.expires_at > ?) THEN 'RESET'
                ELSE 'RESET_EXPIRED' END,
              CASE WHEN p.reset_at IS NOT NULL THEN %s END,
              p.reset_links,
              p.role = 'PRACTICE_ADMIN' OR EXISTS (SELECT FROM core.history h
                WHERE h.subject_id = p.id AND h.type = 'ROLE_CHANGED' AND h.happened_at > ?
                  AND h.details #>> '{ROLE,OLD}' = 'PRACTICE_ADMIN')
            FROM core.person p
              LEFT JOIN core.email e ON e.person_id = p.id AND e.template = 'SIGN_IN_RESET'
            WHERE p.removed_at IS NULL
            UNION ALL
            SELECT i.id, i.name, i.email, i.role,
              CASE WHEN i.expires_at <= ? THEN 'EXPIRED' ELSE 'WAITING' END,
              %s,
              i.times_sent,
              false
            FROM core.invitation i LEFT JOIN core.email e ON e.invitation_id = i.id
            WHERE i.state = 'OPEN'
            ORDER BY 2, 1\
            """
                .formatted(EmailState.SQL, EmailState.SQL))) {
      var now = clock.instant().atOffset(ZoneOffset.UTC);
      question.setObject(1, now);
      question.setObject(2, now.minus(STILL_PRACTICE_ADMIN));
      question.setObject(3, now);
      try (var answer = question.executeQuery()) {
        var people = new ArrayList<Person>();
        while (answer.next()) {
          var emailState = answer.getString(6);
          people.add(
              new Person(
                  answer.getObject(1, UUID.class),
                  answer.getString(2),
                  answer.getString(3),
                  Role.valueOf(answer.getString(4)),
                  InvitationState.valueOf(answer.getString(5)),
                  emailState == null ? null : EmailState.valueOf(emailState),
                  answer.getInt(7),
                  answer.getBoolean(8)));
        }
        return people;
      }
    }
  }
}
