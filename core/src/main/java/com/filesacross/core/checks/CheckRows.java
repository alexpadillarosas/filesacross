package com.filesacross.core.checks;

import com.filesacross.core.checks.ChecksOverview.Check;
import com.filesacross.core.checks.ChecksOverview.PracticeAdmin;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.gate.PracticeCheck;
import com.filesacross.core.identity.Standing;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * The rows of core.practice_check and core.practice_identity, for the practice of the transaction.
 */
final class CheckRows {

  /** A check with the details it belongs to. */
  record Row(
      UUID identity,
      PracticeCheck kind,
      UUID by,
      Instant at,
      int timesRecorded,
      String registerName,
      String listing,
      PracticeAdmin practiceAdmin) {

    Check shown(String name) {
      return new Check(kind, name, at, timesRecorded, registerName, listing, practiceAdmin);
    }
  }

  private CheckRows() {}

  /** Those that count now. */
  static List<Row> current(Connection connection) throws SQLException {
    try (var question =
            connection.prepareStatement(
                """
                SELECT c.identity_id, c.kind, c.checked_by, c.checked_at, c.times_recorded,
                  c.register_name, c.listing, c.practice_admin_id, c.admin_name, c.admin_email
                FROM core.practice p CROSS JOIN core.current_checks(p.id)
                  JOIN core.practice_check c ON c.identity_id = found_identity_id AND c.kind = found_kind\
                """);
        var answer = question.executeQuery()) {
      var rows = new ArrayList<Row>();
      while (answer.next()) {
        var practiceAdmin = answer.getObject(8, UUID.class);
        rows.add(
            new Row(
                answer.getObject(1, UUID.class),
                PracticeCheck.valueOf(answer.getString(2)),
                answer.getObject(3, UUID.class),
                answer.getObject(4, OffsetDateTime.class).toInstant(),
                answer.getInt(5),
                answer.getString(6),
                answer.getString(7),
                practiceAdmin == null
                    ? null
                    : new PracticeAdmin(practiceAdmin, answer.getString(9), answer.getString(10))));
      }
      rows.sort(Comparator.comparing(Row::kind));
      return List.copyOf(rows);
    }
  }

  /** The details as they are now, for the first check of them. */
  static void addIdentity(Connection connection, UUID id, Standing standing) throws SQLException {
    var now = standing.now();
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.practice_identity (id, version, name, abn, phone, reply_inbox)
            VALUES (?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, id);
      change.setInt(2, standing.version());
      change.setString(3, now.name());
      change.setString(4, now.abn());
      change.setString(5, now.phone());
      change.setString(6, now.replyInbox());
      change.executeUpdate();
    }
  }

  /** Adds it, or takes the place of the one before. */
  static void store(Connection connection, Row check) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.practice_check (identity_id, kind, checked_by, checked_at,
              times_recorded, register_name, listing, practice_admin_id, admin_name, admin_email)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (identity_id, kind) DO UPDATE SET checked_by = excluded.checked_by,
              checked_at = excluded.checked_at, times_recorded = excluded.times_recorded,
              register_name = excluded.register_name, listing = excluded.listing,
              practice_admin_id = excluded.practice_admin_id, admin_name = excluded.admin_name,
              admin_email = excluded.admin_email\
            """)) {
      change.setObject(1, check.identity());
      change.setString(2, check.kind().name());
      change.setObject(3, check.by());
      change.setObject(4, check.at().atOffset(ZoneOffset.UTC));
      change.setInt(5, check.timesRecorded());
      change.setString(6, check.registerName());
      change.setString(7, check.listing());
      var practiceAdmin = check.practiceAdmin();
      change.setObject(8, practiceAdmin == null ? null : practiceAdmin.id(), Types.OTHER);
      change.setString(9, practiceAdmin == null ? null : practiceAdmin.name());
      change.setString(10, practiceAdmin == null ? null : practiceAdmin.email());
      change.executeUpdate();
    }
  }

  static List<PracticeAdmin> practiceAdmins(Connection connection) throws SQLException {
    try (var question =
            connection.prepareStatement(
                """
                SELECT id, name, email FROM core.person
                WHERE practice_id = core.current_practice() AND role = 'PRACTICE_ADMIN'
                  AND removed_at IS NULL
                ORDER BY lower(coalesce(name, email)), id\
                """);
        var answer = question.executeQuery()) {
      var people = new ArrayList<PracticeAdmin>();
      while (answer.next()) {
        people.add(
            new PracticeAdmin(
                answer.getObject(1, UUID.class), answer.getString(2), answer.getString(3)));
      }
      return List.copyOf(people);
    }
  }

  /** Of the email about these checked details, or null without one. */
  static EmailState emailState(Connection connection, UUID identity) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT %s FROM core.email e WHERE e.practice_identity_id = ?"
                .formatted(EmailState.SQL))) {
      question.setObject(1, identity);
      try (var answer = question.executeQuery()) {
        return answer.next() ? EmailState.valueOf(answer.getString(1)) : null;
      }
    }
  }
}
