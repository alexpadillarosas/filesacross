package com.filesacross.core.invitations;

import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.Links;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.ClosedLink;
import com.filesacross.core.email.Template;
import com.filesacross.core.gate.Role;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.EmailAddress;
import com.filesacross.core.signin.InvitationLinks;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The people of a practice, and those who are invited, as the Super Admin sees and changes them.
 * The gate has already said that this is allowed. Each transaction works for the practice that a
 * lookup found for the ID.
 */
@ApplicationScoped
public class Invitations {

  public enum State {
    JOINED,
    /** For the person to use the link, whatever happened to the email. */
    WAITING,
    /** The link is too old. */
    EXPIRED
  }

  /** What happened to the last email of an open invitation. */
  public enum EmailState {
    NOT_SENT,
    /** At least one try failed. */
    TRYING_AGAIN,
    /** The provider has it, and nothing more is known. */
    SENT,
    DELIVERED,
    /** The provider couldn't deliver it so far. */
    DELAYED,
    /** It came back, and another address may not help. */
    RETURNED,
    NO_MAILBOX,
    /** The person marked it as spam. */
    COMPLAINT,
    /** It could not be sent, and nothing tries it any more. */
    FAILED
  }

  /**
   * @param id the same before and after joining
   * @param emailState null for whoever joined, and when nothing is left of the email
   * @param timesSent how often the invitation was sent, or 0 for whoever joined
   */
  public record Person(
      UUID id,
      String name,
      String email,
      Role role,
      State state,
      EmailState emailState,
      int timesSent) {}

  /** A practice with everybody in it, by name. */
  public record People(UUID practice, String practiceName, List<Person> people) {}

  /**
   * A form as it was typed. The texts can be null.
   *
   * @param form the same each time that this form is sent
   */
  public record NewInvitation(UUID form, String name, String email) {}

  /** What is prepared before the transaction, because encryption may call another service. */
  private record NewLink(String token, ClosedLink closed) {}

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

  /**
   * Invites a Practice Admin: the invitation, its link and its email are added together, or not at
   * all.
   */
  public InvitationResult invite(UUID superAdmin, UUID practice, NewInvitation typed) {
    var name = TypedName.clean(typed.name());
    if (name.isEmpty()) {
      return new InvitationResult.NameMissing();
    }
    if (TypedName.isTooLong(name)) {
      return new InvitationResult.NameTooLong();
    }
    var email = EmailAddress.of(typed.email());
    if (email.isEmpty()) {
      return new InvitationResult.EmailWrong();
    }
    var scope = scopeOfPractice(practice);
    if (scope.isEmpty()) {
      return new InvitationResult.NotFound();
    }
    var address = email.get().value();
    var link = newLink();
    return transactions.run(
        scope.get(),
        connection -> {
          onlyOneAtATime(connection);
          var now = clock.instant();
          var earlier = ofForm(connection, typed.form());
          if (earlier.isPresent()) {
            return sameAs(connection, earlier.get(), name, address);
          }
          if (isTaken(connection, address, null, now)) {
            return new InvitationResult.EmailTaken();
          }
          var id = Ids.next(now);
          var length = SettingValues.time(connection, Setting.INVITATION);
          try (var change =
              connection.prepareStatement(
                  """
                  INSERT INTO core.invitation (id, form_id, name, email, sent_at, expires_at)
                  VALUES (?, ?, ?, ?, ?, ?)\
                  """)) {
            change.setObject(1, id);
            change.setObject(2, typed.form());
            change.setString(3, name);
            change.setString(4, address);
            change.setObject(5, now.atOffset(ZoneOffset.UTC));
            change.setObject(6, now.plus(length).atOffset(ZoneOffset.UTC));
            change.executeUpdate();
          }
          addLinkAndEmail(connection, id, link, now);
          history.record(connection, HistoryEvent.INVITATION_SENT, Actor.person(superAdmin), id);
          return new InvitationResult.Sent(person(connection, id));
        });
  }

  /**
   * With a new link and the whole time again. The link before stops working at once.
   *
   * @param timesSent as the person saw it. When it was sent again since, by a try whose answer was
   *     lost or in another window, nothing more is sent
   */
  public InvitationResult sendAgain(
      UUID superAdmin, UUID invitation, String typedEmail, int timesSent) {
    var email = EmailAddress.of(typedEmail);
    if (email.isEmpty()) {
      return new InvitationResult.EmailWrong();
    }
    var scope = scopeOfInvitation(invitation);
    if (scope.isEmpty()) {
      return new InvitationResult.NotFound();
    }
    var address = email.get().value();
    var link = newLink();
    return transactions.run(
        scope.get(),
        connection -> {
          onlyOneAtATime(connection);
          var now = clock.instant();
          var before = openInvitation(connection, invitation);
          if (before.isEmpty()) {
            return new InvitationResult.Ended();
          }
          if (before.get().timesSent() != timesSent) {
            return before.get().email().equals(address)
                ? new InvitationResult.Sent(before.get())
                : new InvitationResult.FormUsed();
          }
          if (isTaken(connection, address, invitation, now)) {
            return new InvitationResult.EmailTaken();
          }
          InvitationLinks.end(connection, invitation, now);
          var length = SettingValues.time(connection, Setting.INVITATION);
          try (var change =
              connection.prepareStatement(
                  """
                  UPDATE core.invitation SET email = ?, sent_at = ?, expires_at = ?,
                    times_sent = times_sent + 1
                  WHERE id = ? AND state = 'OPEN'\
                  """)) {
            change.setString(1, address);
            change.setObject(2, now.atOffset(ZoneOffset.UTC));
            change.setObject(3, now.plus(length).atOffset(ZoneOffset.UTC));
            change.setObject(4, invitation);
            if (change.executeUpdate() == 0) {
              // The person joined while this waited for the link.
              return new InvitationResult.Ended();
            }
          }
          Outbox.remove(connection, invitation);
          addLinkAndEmail(connection, invitation, link, now);
          if (!before.get().email().equals(address)) {
            history.record(
                connection, HistoryEvent.EMAIL_CHANGED, Actor.person(superAdmin), invitation);
          }
          history.record(
              connection, HistoryEvent.INVITATION_SENT_AGAIN, Actor.person(superAdmin), invitation);
          return new InvitationResult.Sent(person(connection, invitation));
        });
  }

  public enum Cancelled {
    /** Now or before. */
    DONE,
    NOT_FOUND,
    /** Too late: the person belongs to the practice. */
    JOINED
  }

  /** The link stops working at once, and an email that still waits isn't sent. */
  public Cancelled cancel(UUID superAdmin, UUID invitation) {
    var scope = scopeOfInvitation(invitation);
    if (scope.isEmpty()) {
      return Cancelled.NOT_FOUND;
    }
    return transactions.run(
        scope.get(),
        connection -> {
          onlyOneAtATime(connection);
          InvitationLinks.end(connection, invitation, clock.instant());
          try (var change =
              connection.prepareStatement(
                  "UPDATE core.invitation SET state = 'CANCELLED' WHERE id = ? AND state = 'OPEN'")) {
            change.setObject(1, invitation);
            if (change.executeUpdate() == 1) {
              Outbox.remove(connection, invitation);
              history.record(
                  connection,
                  HistoryEvent.INVITATION_CANCELLED,
                  Actor.person(superAdmin),
                  invitation);
              return Cancelled.DONE;
            }
          }
          return hasJoined(connection, invitation) ? Cancelled.JOINED : Cancelled.DONE;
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

  private NewLink newLink() {
    var token = InvitationLinks.newToken();
    return new NewLink(token, outbox.close(links.toJoin(token)));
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
  private InvitationResult sameAs(
      Connection connection, UUID invitation, String name, String address) throws SQLException {
    return list(connection).stream()
        .filter(person -> person.id().equals(invitation))
        .filter(person -> person.name().equals(name) && person.email().equals(address))
        .findFirst()
        .<InvitationResult>map(InvitationResult.Sent::new)
        .orElseGet(InvitationResult.FormUsed::new);
  }

  /** Nothing when the invitation has ended. */
  private Optional<Person> openInvitation(Connection connection, UUID invitation)
      throws SQLException {
    return list(connection).stream()
        .filter(person -> person.id().equals(invitation) && person.state() != State.JOINED)
        .findFirst();
  }

  private static boolean hasJoined(Connection connection, UUID invitation) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM core.invitation WHERE id = ? AND state = 'JOINED'")) {
      question.setObject(1, invitation);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /** For the invitation as it is stored now. */
  private void addLinkAndEmail(Connection connection, UUID invitation, NewLink link, Instant now)
      throws SQLException {
    var length = SettingValues.time(connection, Setting.INVITATION);
    var end = now.plus(length);
    var person = person(connection, invitation);
    InvitationLinks.add(connection, invitation, link.token(), now, end);
    outbox.add(
        connection,
        invitation,
        Letter.of(
            Template.INVITATION,
            Map.of(
                Field.PERSON_NAME,
                person.name(),
                Field.PRACTICE_NAME,
                practiceName(connection),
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

  private Person person(Connection connection, UUID id) throws SQLException {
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
            SELECT id, name, email, role, 'JOINED', NULL, 0 FROM core.person
            UNION ALL
            SELECT i.id, i.name, i.email, 'PRACTICE_ADMIN',
              CASE WHEN i.expires_at <= ? THEN 'EXPIRED' ELSE 'WAITING' END,
              CASE WHEN e.state = 'WAITING' AND e.try_failed THEN 'TRYING_AGAIN'
                WHEN e.state = 'WAITING' THEN 'NOT_SENT'
                WHEN e.state = 'FAILED' THEN 'FAILED'
                WHEN e.state = 'SENT' THEN coalesce(e.report, 'SENT') END,
              i.times_sent
            FROM core.invitation i LEFT JOIN core.email e ON e.invitation_id = i.id
            WHERE i.state = 'OPEN'
            ORDER BY 2, 1\
            """)) {
      question.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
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
                  State.valueOf(answer.getString(5)),
                  emailState == null ? null : EmailState.valueOf(emailState),
                  answer.getInt(7)));
        }
        return people;
      }
    }
  }
}
