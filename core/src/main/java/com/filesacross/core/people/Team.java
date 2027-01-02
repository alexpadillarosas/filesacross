package com.filesacross.core.people;

import com.filesacross.core.access.Grants;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Role;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.history.PracticeChange;
import com.filesacross.core.invitations.Invitations;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.EndedSignIns;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The people of a practice, changed by a Practice Admin of the same one, or by the Super Admin who
 * acts in it. The practice is held first, so that two at the same moment can't leave it without a
 * Practice Admin. Who is invited is in {@link Invitations}.
 */
@ApplicationScoped
public class Team {

  public enum Result {
    /** Now or before. */
    DONE,
    /** Also somebody of another practice. */
    NOT_FOUND,
    /** Nobody could manage the practice then, so nothing changed. */
    LAST_PRACTICE_ADMIN,
    /**
     * Staff who were reset become a Practice Admin only when they have set up the sign-in again.
     * Otherwise a Practice Admin could be reset without a call, with the role given back after it.
     */
    RESET_OPEN
  }

  private record Member(Role role, boolean removed, boolean reset) {}

  private final Transactions transactions;
  private final Invitations invitations;
  private final Grants grants;
  private final History history;
  private final Clock clock;

  public Team(
      Transactions transactions,
      Invitations invitations,
      Grants grants,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.invitations = invitations;
    this.grants = grants;
    this.history = history;
    this.clock = clock;
  }

  /** What {@link #changes} shows. */
  public static final Set<HistoryEvent> CHANGES =
      Set.of(
          HistoryEvent.INVITATION_SENT,
          HistoryEvent.INVITATION_SENT_AGAIN,
          HistoryEvent.EMAIL_CHANGED,
          HistoryEvent.INVITATION_CANCELLED,
          HistoryEvent.INVITATION_ACCEPTED,
          HistoryEvent.ROLE_CHANGED,
          HistoryEvent.PERSON_REMOVED,
          HistoryEvent.SIGN_IN_RESET,
          HistoryEvent.RESET_LINK_SENT_AGAIN,
          HistoryEvent.RESET_CALL_RECORDED);

  /** What was changed about the people and the invitations, and by whom. */
  public PracticeChange.Newest changes(PracticeScope own) {
    return transactions.run(own, connection -> History.changes(connection, CHANGES));
  }

  /** It counts from the next request, because the gate reads the role each time. */
  public Result changeRole(PracticeScope own, SignedIn practiceAdmin, UUID person, Role role) {
    if (role == Role.SUPER_ADMIN) {
      throw new IllegalArgumentException("Nobody of a practice has this role");
    }
    return transactions.run(
        own,
        connection -> {
          PracticeLock.hold(connection, clock, practiceAdmin, Action.CHANGE_ROLE);
          var before = find(connection, person);
          if (before.isEmpty() || before.get().removed()) {
            return Result.NOT_FOUND;
          }
          if (before.get().role() == role) {
            return Result.DONE;
          }
          if (isLastPracticeAdmin(connection, person, before.get())) {
            return Result.LAST_PRACTICE_ADMIN;
          }
          if (role == Role.PRACTICE_ADMIN && before.get().reset()) {
            return Result.RESET_OPEN;
          }
          if (role != Role.PRACTICE_ADMIN) {
            invitations.cancelAllBy(connection, person, practiceAdmin.actor());
          }
          try (var change =
              connection.prepareStatement("UPDATE core.person SET role = ? WHERE id = ?")) {
            change.setString(1, role.name());
            change.setObject(2, person);
            change.executeUpdate();
          }
          grants.endAllBy(connection, person, practiceAdmin.actor());
          if (role != Role.PRACTICE_ADMIN) {
            Outbox.removeNewsTo(connection, person);
          }
          history.record(
              connection,
              HistoryEvent.ROLE_CHANGED,
              practiceAdmin.actor(),
              person,
              Detail.changed(before.get().role(), role));
          return Result.DONE;
        });
  }

  /**
   * Everything that the person could sign in with ends at once, and so do the invitations that the
   * person sent and nobody has used, and the forms opened with a code of theirs: whoever left can't
   * bring in anybody any more.
   */
  public Result remove(PracticeScope own, SignedIn practiceAdmin, UUID person) {
    return transactions.run(
        own,
        connection -> {
          PracticeLock.hold(connection, clock, practiceAdmin, Action.REMOVE_PERSON);
          var before = find(connection, person);
          if (before.isEmpty()) {
            return Result.NOT_FOUND;
          }
          if (before.get().removed()) {
            return Result.DONE;
          }
          if (isLastPracticeAdmin(connection, person, before.get())) {
            return Result.LAST_PRACTICE_ADMIN;
          }
          invitations.cancelAllBy(connection, person, practiceAdmin.actor());
          var ended = EndedSignIns.remove(connection, person, clock.instant());
          grants.endAllBy(connection, person, practiceAdmin.actor());
          history.record(
              connection,
              HistoryEvent.PERSON_REMOVED,
              practiceAdmin.actor(),
              person,
              Detail.of(Detail.Name.ROLE, before.get().role()),
              Detail.of(Detail.Name.COMPUTERS, ended.computers()),
              Detail.of(Detail.Name.SESSIONS, ended.sessions()));
          return Result.DONE;
        });
  }

  private static Optional<Member> find(Connection connection, UUID person) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT role, removed_at IS NOT NULL, reset_at IS NOT NULL FROM core.person WHERE id = ?")) {
      question.setObject(1, person);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Member(
                    Role.valueOf(answer.getString(1)), answer.getBoolean(2), answer.getBoolean(3)))
            : Optional.empty();
      }
    }
  }

  /**
   * Whether nobody else could manage the practice. An invitation doesn't count, and neither does a
   * Practice Admin who was reset and hasn't set up the sign-in again: nobody knows whether they
   * will.
   */
  private static boolean isLastPracticeAdmin(Connection connection, UUID person, Member member)
      throws SQLException {
    if (member.role() != Role.PRACTICE_ADMIN) {
      return false;
    }
    try (var question =
        connection.prepareStatement(
            """
            SELECT 1 FROM core.person WHERE role = 'PRACTICE_ADMIN' AND removed_at IS NULL
              AND reset_at IS NULL AND id <> ? LIMIT 1\
            """)) {
      question.setObject(1, person);
      try (var answer = question.executeQuery()) {
        return !answer.next();
      }
    }
  }
}
