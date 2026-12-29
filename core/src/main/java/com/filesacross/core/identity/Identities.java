package com.filesacross.core.identity;

import com.filesacross.core.email.Field;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.gate.PracticeCheck;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Standing.Checked;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The details of a practice that its checks belong to, for the practice of the transaction. Whoever
 * changes one of them calls {@link #beforeChange} first, which records it and tells people. That no
 * earlier check counts any more doesn't depend on it: the database sees to that.
 */
@ApplicationScoped
public class Identities {

  /** The email is useless when the practice was checked again, which removes it anyway. */
  private static final Duration LONGEST_WAIT = Duration.ofDays(30);

  private final Outbox outbox;
  private final History history;
  private final Clock clock;

  public Identities(Outbox outbox, History history, Clock clock) {
    this.outbox = outbox;
    this.history = history;
    this.clock = clock;
  }

  /** Null when the transaction works for no practice. */
  public static Standing standing(Connection connection) throws SQLException {
    try (var question =
            connection.prepareStatement(
                """
                SELECT p.identity_version, p.name, p.abn, p.phone,
                  (SELECT r.address FROM core.reply_inbox r WHERE r.state = 'CONFIRMED'),
                  ARRAY(SELECT found_kind FROM core.current_checks(p.id)),
                  i.id, i.name, i.abn, i.phone, i.reply_inbox,
                  (SELECT max(c.checked_at) FROM core.practice_check c WHERE c.identity_id = i.id)
                FROM core.practice p
                  LEFT JOIN core.practice_identity i ON i.id = core.last_checked_identity(p.id)\
                """);
        var answer = question.executeQuery()) {
      if (!answer.next()) {
        return null;
      }
      var checks = EnumSet.noneOf(PracticeCheck.class);
      for (var check : (String[]) answer.getArray(6).getArray()) {
        checks.add(PracticeCheck.valueOf(check));
      }
      var last = answer.getObject(7, UUID.class);
      return new Standing(
          answer.getInt(1),
          new Identity(
              answer.getString(2), answer.getString(3), answer.getString(4), answer.getString(5)),
          checks,
          last == null
              ? null
              : new Checked(
                  last,
                  new Identity(
                      answer.getString(8),
                      answer.getString(9),
                      answer.getString(10),
                      answer.getString(11)),
                  answer.getObject(12, OffsetDateTime.class).toInstant()));
    }
  }

  /**
   * With the change that follows, no check counts any more, also when the old value comes back
   * later. Somebody who had checked everything is told, once. The caller holds the lock of the
   * practice, and changes something.
   */
  public void beforeChange(Connection connection, Actor by, UUID practice) throws SQLException {
    var before = standing(connection);
    if (!before.checks().isEmpty()) {
      history.record(connection, HistoryEvent.PRACTICE_CHECKS_ENDED, by, practice);
    }
    if (before.isChecked()) {
      var checked = before.lastChecked();
      outbox.addWithoutAddress(
          connection,
          Subject.checkedDetails(checked.id()),
          Wordings.letter(
              connection,
              Template.PRACTICE_CHANGED,
              Map.of(Field.PRACTICE_NAME, checked.identity().name())),
          clock.instant().plus(LONGEST_WAIT));
    }
  }

  /**
   * Where emails about its open work go (G-16): the Reply Inbox that was checked last, or nothing
   * when nobody ever checked one. A newer one counts only once it was checked too, because somebody
   * may have taken over the sign-in that changed it.
   */
  public static Optional<String> inboxForNotices(Connection connection) throws SQLException {
    return Optional.ofNullable(standing(connection))
        .map(Standing::lastChecked)
        .map(checked -> checked.identity().replyInbox());
  }

  /**
   * What emails call the practice (AD-9): the last checked name, or the one that the Super Admin
   * gave it. Never one that somebody of the practice typed and nobody checked.
   */
  public static String nameForEmails(Connection connection) throws SQLException {
    try (var question =
            connection.prepareStatement(
                """
                SELECT coalesce(i.name, p.given_name) FROM core.practice p
                  LEFT JOIN core.practice_identity i ON i.id = core.last_checked_identity(p.id)\
                """);
        var answer = question.executeQuery()) {
      answer.next();
      return answer.getString(1);
    }
  }
}
