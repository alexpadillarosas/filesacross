package com.filesacross.transfers.requests;

import com.filesacross.core.files.FileKind;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** What was printed for a Request, and the form that somebody signed on paper for it. */
final class PaperFormRows {

  /**
   * SQL: the moment from which the signature on the paper of the Request "r" counts, or null
   * without one. That is the beginning of its day in the practice of the transaction.
   *
   * @see com.filesacross.core.settings.TimeZones
   */
  static final String SIGNED_AT =
      """
      (SELECT f.signed_on::timestamp AT TIME ZONE coalesce(c.time_zone, 'Australia/Sydney')
        FROM transfers.paper_form f JOIN core.practice c ON c.id = f.practice_id
        WHERE f.request_id = r.id)\
      """;

  private PaperFormRows() {}

  /**
   * One content that was printed.
   *
   * @param number the version that stands on it
   */
  record Print(UUID id, int number, String fingerprint, Instant firstAt) {}

  /**
   * The last version, or nothing when none was printed. Whoever wants it to stay holds the pack.
   */
  static Optional<Print> newest(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, number, fingerprint, first_printed_at FROM transfers.paper_print
            WHERE request_id = ? ORDER BY number DESC LIMIT 1\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Print(
                    answer.getObject(1, UUID.class),
                    answer.getInt(2),
                    answer.getString(3),
                    answer.getObject(4, OffsetDateTime.class).toInstant()))
            : Optional.empty();
      }
    }
  }

  /** The entry is that of the Request, which the paper names. */
  static void addPrint(
      Connection connection, UUID request, Print print, UUID entry, int words, UUID person)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.paper_print (id, request_id, number, entry_id, fingerprint, words,
              first_printed_at, printed_by)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, print.id());
      change.setObject(2, request);
      change.setInt(3, print.number());
      change.setObject(4, entry);
      change.setString(5, print.fingerprint());
      change.setInt(6, words);
      change.setObject(7, print.firstAt().atOffset(ZoneOffset.UTC));
      change.setObject(8, person);
      change.executeUpdate();
    }
  }

  /**
   * What somebody confirmed.
   *
   * @param file that is kept
   */
  record Confirmed(
      UUID print,
      UUID file,
      FileKind kind,
      LocalDate signedOn,
      WhoSigns who,
      UUID person,
      Instant at) {}

  /** The pack is frozen already, and its Request still waits. The database checks both. */
  static void add(Connection connection, UUID request, Confirmed form) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.paper_form (request_id, print_id, file_id, kind, signed_on,
              helper_name, signer_name, signer_email, signer_phone, authority, authority_words,
              confirmed_by, confirmed_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)\
            """)) {
      var signer = form.who() instanceof WhoSigns.SomeoneElse one ? one : null;
      change.setObject(1, request);
      change.setObject(2, form.print());
      change.setObject(3, form.file());
      change.setString(4, form.kind().name());
      change.setObject(5, form.signedOn());
      change.setString(6, form.who() instanceof WhoSigns.Patient(var helper) ? helper : null);
      change.setString(7, signer == null ? null : signer.name());
      change.setString(8, signer == null ? null : signer.email());
      change.setString(9, signer == null ? null : signer.phone());
      change.setString(10, signer == null ? null : signer.authority().name());
      change.setString(11, signer == null ? null : signer.words());
      change.setObject(12, form.person());
      change.setObject(13, form.at().atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  static boolean has(Connection connection, UUID request) throws SQLException {
    return fileOf(connection, request).isPresent();
  }

  /** What was confirmed for this Request. Nothing without a form on paper. */
  static Optional<UUID> fileOf(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT file_id FROM transfers.paper_form WHERE request_id = ?")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(answer.getObject(1, UUID.class)) : Optional.empty();
      }
    }
  }

  static Optional<FileKind> kindOf(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT kind FROM transfers.paper_form WHERE request_id = ?")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(FileKind.valueOf(answer.getString(1)))
            : Optional.empty();
      }
    }
  }

  /** Those of one SigningPack, by their Requests. */
  static Map<UUID, PaperForm> ofPack(Connection connection, UUID pack, PatientDetails patient)
      throws SQLException {
    var found = new HashMap<UUID, PaperForm>();
    try (var question =
        connection.prepareStatement(
            """
            SELECT f.request_id, n.number, f.kind, f.signed_on, f.helper_name, f.signer_name,
              f.signer_email, f.signer_phone, f.authority, f.authority_words, f.confirmed_at, b.name,
              r.sent_to IS NOT NULL, c.version, c.seen, c.checked_by, p.name, c.checked_at
            FROM transfers.paper_form f JOIN transfers.request r ON r.id = f.request_id
              JOIN transfers.paper_print n ON n.id = f.print_id
              LEFT JOIN core.person b ON b.id = f.confirmed_by
              LEFT JOIN transfers.paper_signer_check c ON c.request_id = f.request_id
              LEFT JOIN core.person p ON p.id = c.checked_by
            WHERE r.pack_id = ?\
            """)) {
      question.setObject(1, pack);
      try (var answer = question.executeQuery()) {
        while (answer.next()) {
          var signer = answer.getString(6);
          WhoSigns who =
              signer == null
                  ? new WhoSigns.Patient(answer.getString(5))
                  : new WhoSigns.SomeoneElse(
                      signer,
                      answer.getString(7),
                      answer.getString(8),
                      Authority.valueOf(answer.getString(9)),
                      answer.getString(10));
          var checkedBy = answer.getObject(16, UUID.class);
          found.put(
              answer.getObject(1, UUID.class),
              new PaperForm(
                  answer.getInt(2),
                  FileKind.valueOf(answer.getString(3)),
                  answer.getObject(4, LocalDate.class),
                  who,
                  checkedBy == null
                      ? null
                      : new SignerCheck(
                          answer.getInt(14),
                          answer.getString(15),
                          checkedBy,
                          answer.getString(17),
                          answer.getObject(18, OffsetDateTime.class).toInstant()),
                  signer != null && PackRows.isSameName(connection, signer, patient.name()),
                  answer.getBoolean(13),
                  answer.getObject(11, OffsetDateTime.class).toInstant(),
                  answer.getString(12)));
        }
      }
    }
    return found;
  }

  static Optional<SignerCheck> check(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT c.version, c.seen, c.checked_by, p.name, c.checked_at
            FROM transfers.paper_signer_check c LEFT JOIN core.person p ON p.id = c.checked_by
            WHERE c.request_id = ?\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new SignerCheck(
                    answer.getInt(1),
                    answer.getString(2),
                    answer.getObject(3, UUID.class),
                    answer.getString(4),
                    answer.getObject(5, OffsetDateTime.class).toInstant()))
            : Optional.empty();
      }
    }
  }

  /** The first one, or a correction, of which only the last one stays. */
  static void saveCheck(Connection connection, UUID request, String seen, UUID person, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.paper_signer_check AS c (request_id, seen, checked_by, checked_at)
            VALUES (?, ?, ?, ?)
            ON CONFLICT (request_id) DO UPDATE SET (version, seen, checked_by, checked_at) =
              (c.version + 1, excluded.seen, excluded.checked_by, excluded.checked_at)\
            """)) {
      change.setObject(1, request);
      change.setString(2, seen);
      change.setObject(3, person);
      change.setObject(4, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }
}
