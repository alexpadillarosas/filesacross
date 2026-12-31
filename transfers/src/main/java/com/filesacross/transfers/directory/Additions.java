package com.filesacross.transfers.directory;

import com.filesacross.core.details.AustralianState;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/** Who added which entry, and when. Each transaction sees only what its own practice added. */
final class Additions {

  private static final Duration DAY = Duration.ofDays(1);

  /** What a form added, with the details that only the shared answer leaves out. */
  record Earlier(DirectoryEntry entry, String email) {

    boolean isSameAs(NewEntry other) {
      return new NewEntry(
              entry.name(), entry.suburb(), entry.state(), entry.phone(), entry.listing(), email)
          .equals(other);
    }
  }

  private Additions() {}

  static Optional<Earlier> ofForm(Connection connection, UUID form) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT e.id, e.name, e.suburb, e.state, e.phone, e.listing, d.unconfirmed_email,
              (SELECT a.address FROM transfers.directory_address a
                WHERE a.entry_id = e.id AND\s\
            """
                + Addresses.IS_IN_USE
                + """
                ), e.same_as, e.is_rejected
                FROM transfers.directory_addition d JOIN transfers.directory_entry e ON e.id = d.entry_id
                WHERE d.form_id = ?\
                """)) {
      question.setObject(1, form);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Earlier(
                    new DirectoryEntry(
                        answer.getObject(1, UUID.class),
                        answer.getString(2),
                        answer.getString(3),
                        AustralianState.valueOf(answer.getString(4)),
                        answer.getString(5),
                        answer.getString(6),
                        answer.getString(8),
                        answer.getObject(9, UUID.class),
                        answer.getBoolean(10)),
                    answer.getString(7)))
            : Optional.empty();
      }
    }
  }

  /**
   * The address that somebody of the own practice typed when they added an entry. Nothing when they
   * typed none, or when another practice added it, which nobody here may learn.
   */
  static Optional<String> typedEmail(Connection connection, UUID entry) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT unconfirmed_email FROM transfers.directory_addition WHERE entry_id = ?")) {
      question.setObject(1, entry);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.ofNullable(answer.getString(1)) : Optional.empty();
      }
    }
  }

  /**
   * Whether this person of the own practice added the entry, also in another practice that they
   * left. They are recognised by their email address. It never says which practice that was.
   */
  static boolean isBy(Connection connection, UUID entry, UUID person) throws SQLException {
    try (var question = connection.prepareStatement("SELECT transfers.was_added_by(?, ?)")) {
      question.setObject(1, entry);
      question.setObject(2, person);
      try (var answer = question.executeQuery()) {
        return answer.next() && answer.getBoolean(1);
      }
    }
  }

  /** Nothing when the practice can add another one now, or else the moment when it can. */
  static Optional<Instant> waitUntil(Connection connection, Instant now) throws SQLException {
    var limit = SettingValues.count(connection, Setting.SHARED_ENTRIES_PER_DAY);
    try (var question =
        connection.prepareStatement(
            """
            SELECT added_at FROM transfers.directory_addition WHERE added_at > ?
            ORDER BY added_at DESC OFFSET ? LIMIT 1\
            """)) {
      question.setObject(1, now.minus(DAY).atOffset(ZoneOffset.UTC));
      question.setInt(2, limit - 1);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(answer.getObject(1, OffsetDateTime.class).toInstant().plus(DAY))
            : Optional.empty();
      }
    }
  }

  /** So that nothing is left to wait for when the entry is added. */
  static void holdPerson(Connection connection, UUID person) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT 1 FROM core.person WHERE id = ? FOR KEY SHARE")) {
      question.setObject(1, person);
      question.execute();
    }
  }

  /**
   * @param email or null. Only what somebody typed, so no other practice sees it
   */
  static void add(
      Connection connection, UUID entry, UUID person, UUID form, Instant now, String email)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.directory_addition (entry_id, added_by, added_at, form_id,
              unconfirmed_email)
            VALUES (?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, entry);
      change.setObject(2, person);
      change.setObject(3, now.atOffset(ZoneOffset.UTC));
      change.setObject(4, form);
      change.setString(5, email);
      change.executeUpdate();
    }
  }
}
