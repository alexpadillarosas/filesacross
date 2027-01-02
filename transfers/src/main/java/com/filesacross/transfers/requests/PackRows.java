package com.filesacross.transfers.requests;

import com.filesacross.core.details.TimeZones;
import com.filesacross.core.files.Wanted;
import com.filesacross.core.gate.SigningDevice;
import com.filesacross.core.history.History;
import com.filesacross.transfers.directory.Directory;
import com.filesacross.transfers.directory.DirectoryEntry;
import com.filesacross.transfers.requests.SigningPack.Request;
import com.filesacross.transfers.requests.SigningPack.SignedForm;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** SigningPacks in the database, and what is read of Requests. Only the lifecycle writes those. */
final class PackRows {

  private static final Duration DAY = Duration.ofDays(1);

  /** Hardly anybody has more. The newest ones are enough to know. */
  private static final int MOST_EXISTING = 20;

  private static final String DETAILS =
      "patient_name, date_of_birth, previous_name, patient_email, patient_phone,"
          + " someone_else_signs, appointment_date";

  private PackRows() {}

  /** Until the transaction ends. Always after the practice, and before a Request. */
  static void hold(Connection connection, UUID pack) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM transfers.signing_pack WHERE id = ? FOR NO KEY UPDATE")) {
      question.setObject(1, pack);
      question.execute();
    }
  }

  static Optional<UUID> ofForm(Connection connection, UUID form) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT id FROM transfers.signing_pack WHERE form_id = ?")) {
      question.setObject(1, form);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(answer.getObject(1, UUID.class)) : Optional.empty();
      }
    }
  }

  static Optional<SigningPack> read(Connection connection, UUID pack) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT "
                + DETAILS
                + """
                , p.version, prepared_at, p.signed_at IS NOT NULL, f.signed_at, f.method,
                  f.device, f.helper_name, p.signed_at IS NOT NULL
                FROM transfers.signing_pack p LEFT JOIN transfers.signed_form f ON f.pack_id = p.id
                WHERE p.id = ?\
                """)) {
      question.setObject(1, pack);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return Optional.empty();
        }
        var patient =
            new PatientDetails(
                answer.getString(1),
                answer.getObject(2, LocalDate.class),
                answer.getString(3),
                answer.getString(4),
                answer.getString(5),
                answer.getBoolean(6));
        var isFrozen = answer.getBoolean(15);
        var requests = requestsOf(connection, pack, isFrozen ? patient : null);
        return Optional.of(
            new SigningPack(
                pack,
                answer.getInt(8),
                patient,
                answer.getObject(7, LocalDate.class),
                answer.getObject(9, OffsetDateTime.class).toInstant(),
                answer.getBoolean(10),
                isFrozen,
                PatientCheckRows.of(connection, pack).orElse(null),
                isFrozen && wasSent(connection, requests),
                signedForm(connection, pack, patient, requests, answer),
                requests));
      }
    }
  }

  /** Whom the Record of a Request is about, or nothing without a date of birth. */
  static Optional<Wanted> wanted(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT p.patient_name, p.previous_name, p.date_of_birth
            FROM transfers.request r JOIN transfers.signing_pack p ON p.id = r.pack_id
            WHERE r.id = ? AND p.date_of_birth IS NOT NULL\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Wanted(
                    answer.getString(1), answer.getString(2), answer.getObject(3, LocalDate.class)))
            : Optional.empty();
      }
    }
  }

  private static SignedForm signedForm(
      Connection connection,
      UUID pack,
      PatientDetails patient,
      List<Request> requests,
      ResultSet answer)
      throws SQLException {
    var at = answer.getObject(11, OffsetDateTime.class);
    if (at == null) {
      return null;
    }
    var signer = SignerRows.of(connection, pack).orElse(null);
    return new SignedForm(
        at.toInstant(),
        SigningMethod.valueOf(answer.getString(12)),
        SigningDevice.valueOf(answer.getString(13)),
        patient.someoneElseSigns() ? signer : new WhoSigns.Patient(answer.getString(14)),
        SignerRows.check(connection, pack).orElse(null),
        signer != null && isSameName(connection, signer.name(), patient.name()),
        FormEmailRows.signed(connection, pack),
        wasSent(connection, requests.stream().filter(one -> one.paper() == null).toList()));
  }

  private static boolean wasSent(Connection connection, List<Request> requests)
      throws SQLException {
    return History.everHad(connection, requests.stream().map(Request::id).toList(), Status.SENT);
  }

  /**
   * The same with what a page must know that offers to close those that a corrected form takes the
   * place of. They were signed and not sent.
   */
  static SigningPack withClosings(Connection connection, SigningPack pack, Instant now)
      throws SQLException {
    var zone = TimeZones.zone(connection);
    var all = new ArrayList<Request>();
    for (var one : pack.requests()) {
      var rule =
          one.status() == Status.READY_TO_SEND
              ? Reopening.afterClosing(connection, one.id(), now)
              : Optional.<Reopening>empty();
      all.add(
          rule.isEmpty()
              ? one
              : one.with(
                  new SigningPack.Closing(
                      RequestRows.sinceOf(connection, one.id()),
                      OpenedRequest.Reopen.of(rule.get(), pack, one.id(), zone))));
    }
    return pack.with(List.copyOf(all));
  }

  /** Whether two names are the same. Capitals, accents, signs and spaces don't matter. */
  static boolean isSameName(Connection connection, String one, String other) throws SQLException {
    return Directory.wordsOf(connection, one).equals(Directory.wordsOf(connection, other));
  }

  private record Row(
      UUID id,
      UUID pack,
      String reference,
      Status status,
      UUID entry,
      UUID namedAs,
      Instant at,
      ClosedReason reason,
      CloseChoice choice,
      DirectoryEntry typed) {

    /** That of the Directory, or else what the Patient wrote. */
    DirectoryEntry oldPractice(Map<UUID, DirectoryEntry> entries) {
      return entry == null ? typed : entries.get(entry);
    }
  }

  /**
   * @param patient null while nobody has signed anything of it
   */
  private static List<Request> requestsOf(Connection connection, UUID pack, PatientDetails patient)
      throws SQLException {
    var papers =
        patient == null
            ? Map.<UUID, PaperForm>of()
            : PaperFormRows.ofPack(connection, pack, patient);
    try (var question =
        connection.prepareStatement(
            """
            SELECT r.id, r.pack_id, r.reference, r.status, r.entry_id, r.created_at, r.closed_reason,
              r.closed_choice, r.named_as, t.id, t.name, t.suburb
            FROM transfers.request r LEFT JOIN transfers.typed_recipient t
              ON (t.pack_id, t.id) = (r.pack_id, r.typed_id)
            WHERE r.pack_id = ?\
            """)) {
      question.setObject(1, pack);
      return withEntries(
          connection,
          rows(question),
          (row, entries) -> {
            var entry = row.oldPractice(entries);
            return new Request(
                row.id(),
                row.reference(),
                row.status(),
                row.reason(),
                row.choice(),
                entry,
                entries.get(row.namedAs()),
                entries.get(entry.sameAs()),
                papers.get(row.id()),
                null);
          },
          Comparator.comparing((Request request) -> request.oldPractice().name())
              .thenComparing(request -> request.oldPractice().suburb())
              .thenComparing(Request::id));
    }
  }

  /**
   * Open Requests for the same Patient to one of these Old Practices, the newest first. A previous
   * name of either is a name, too. Capitals, accents, signs and spaces don't matter. Two entries
   * that were merged are the same Old Practice, also while a Request still has the other one.
   *
   * @param except a SigningPack that they don't belong to, or null
   */
  static List<ExistingRequest> existing(
      Connection connection, PatientDetails patient, Collection<UUID> chosen, UUID except)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            WITH meant AS (SELECT coalesce(same_as, id) AS id FROM transfers.directory_entry
              WHERE id = ANY (?))
            SELECT r.id, r.pack_id, r.reference, r.status, r.entry_id, r.created_at,
              r.closed_reason, r.closed_choice, r.named_as, NULL::uuid, NULL, NULL
            FROM transfers.request r JOIN transfers.signing_pack p ON p.id = r.pack_id
            WHERE p.date_of_birth = ?
              AND ARRAY[p.name_words, p.previous_name_words]
                && ARRAY[transfers.words_of(?), transfers.words_of(?)]
              AND r.entry_id IN (SELECT id FROM meant UNION ALL SELECT d.id
                FROM transfers.directory_entry d JOIN meant m ON d.same_as = m.id)
              AND r.status NOT IN ('COMPLETE', 'CLOSED')
              AND p.id IS DISTINCT FROM ?::uuid
            ORDER BY r.created_at DESC, r.id DESC LIMIT ?\
            """)) {
      question.setArray(1, connection.createArrayOf("uuid", chosen.toArray()));
      question.setObject(2, patient.dateOfBirth());
      question.setString(3, patient.name());
      question.setString(4, patient.previousName());
      question.setObject(5, except, java.sql.Types.OTHER);
      question.setInt(6, MOST_EXISTING);
      return existingIn(connection, rows(question));
    }
  }

  /** Those of one SigningPack, also when they ended. */
  static List<ExistingRequest> allOf(Connection connection, UUID pack) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT r.id, r.pack_id, r.reference, r.status, r.entry_id, r.created_at, r.closed_reason,
              r.closed_choice, r.named_as, t.id, t.name, t.suburb
            FROM transfers.request r LEFT JOIN transfers.typed_recipient t
              ON (t.pack_id, t.id) = (r.pack_id, r.typed_id)
            WHERE r.pack_id = ?\
            """)) {
      question.setObject(1, pack);
      return existingIn(connection, rows(question));
    }
  }

  private static List<ExistingRequest> existingIn(Connection connection, List<Row> rows)
      throws SQLException {
    return withEntries(
        connection,
        rows,
        (row, entries) ->
            new ExistingRequest(
                row.id(), row.pack(), row.reference(), row.oldPractice(entries), row.at()),
        Comparator.comparing(ExistingRequest::preparedAt)
            .reversed()
            .thenComparing(one -> one.oldPractice().name())
            .thenComparing(ExistingRequest::id));
  }

  private static List<Row> rows(PreparedStatement question) throws SQLException {
    var rows = new ArrayList<Row>();
    try (var answer = question.executeQuery()) {
      while (answer.next()) {
        rows.add(
            new Row(
                answer.getObject(1, UUID.class),
                answer.getObject(2, UUID.class),
                answer.getString(3),
                Known.of(Status.class, answer.getString(4)),
                answer.getObject(5, UUID.class),
                answer.getObject(9, UUID.class),
                answer.getObject(6, OffsetDateTime.class).toInstant(),
                Known.of(ClosedReason.class, answer.getString(7)),
                Known.of(CloseChoice.class, answer.getString(8)),
                typed(answer, 10)));
      }
    }
    return rows;
  }

  /**
   * What the Patient wrote, or null.
   *
   * @param first of three columns: its ID, its name and its suburb
   */
  static DirectoryEntry typed(ResultSet answer, int first) throws SQLException {
    var id = answer.getObject(first, UUID.class);
    return id == null
        ? null
        : DirectoryEntry.typed(id, answer.getString(first + 1), answer.getString(first + 2));
  }

  private static <T> List<T> withEntries(
      Connection connection,
      List<Row> rows,
      BiFunction<Row, Map<UUID, DirectoryEntry>, T> make,
      Comparator<T> order)
      throws SQLException {
    var ids =
        rows.stream()
            .flatMap(row -> Stream.of(row.entry(), row.namedAs()))
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    var found = new HashMap<>(Directory.entries(connection, ids));
    var staying =
        found.values().stream()
            .map(DirectoryEntry::sameAs)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    if (!found.keySet().containsAll(staying)) {
      found.putAll(Directory.entries(connection, staying));
    }
    return rows.stream().map(row -> make.apply(row, found)).sorted(order).toList();
  }

  static void add(
      Connection connection,
      UUID pack,
      PatientDetails patient,
      LocalDate appointment,
      UUID form,
      UUID person,
      Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            "INSERT INTO transfers.signing_pack ("
                + DETAILS
                + ", id, form_id, prepared_by, prepared_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
      fill(change, patient, appointment);
      change.setObject(8, pack);
      change.setObject(9, form);
      change.setObject(10, person);
      change.setObject(11, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /**
   * One that somebody signs on the public page at this moment, so nobody prepared it. Nothing else
   * can have the ID of its form.
   *
   * @return false when there is one with this ID or this form already. Then nothing was changed
   */
  static boolean addSigned(
      Connection connection, UUID pack, PatientDetails patient, UUID form, Instant signedAt)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            "INSERT INTO transfers.signing_pack ("
                + DETAILS
                + ", id, form_id, prepared_at, signed_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
                + " ON CONFLICT DO NOTHING")) {
      fill(change, patient, null);
      change.setObject(8, pack);
      change.setObject(9, form);
      change.setObject(10, signedAt.atOffset(ZoneOffset.UTC));
      change.setObject(11, signedAt.atOffset(ZoneOffset.UTC));
      return change.executeUpdate() == 1;
    }
  }

  static void save(Connection connection, UUID pack, PatientDetails patient, LocalDate appointment)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.signing_pack SET ("
                + DETAILS
                + ", version) = (?, ?, ?, ?, ?, ?, ?, version + 1) WHERE id = ?")) {
      fill(change, patient, appointment);
      change.setObject(8, pack);
      change.executeUpdate();
    }
  }

  private static void fill(PreparedStatement change, PatientDetails patient, LocalDate appointment)
      throws SQLException {
    change.setString(1, patient.name());
    change.setObject(2, patient.dateOfBirth());
    change.setString(3, patient.previousName());
    change.setString(4, patient.email());
    change.setString(5, patient.phone());
    change.setBoolean(6, patient.someoneElseSigns());
    change.setObject(7, appointment, java.sql.Types.DATE);
  }

  /** What the Patient said is wrong, or null. */
  static FormProblem correction(Connection connection, UUID pack) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT correction FROM transfers.signing_pack WHERE id = ?")) {
      question.setObject(1, pack);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Known.of(FormProblem.class, answer.getString(1)) : null;
      }
    }
  }

  /**
   * It is no change of what the pack says, so the version stays.
   *
   * @param problem or null when nothing is wrong any more
   */
  static void saveCorrection(Connection connection, UUID pack, FormProblem problem)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.signing_pack SET correction = ? WHERE id = ?")) {
      change.setString(1, problem == null ? null : problem.name());
      change.setObject(2, pack);
      change.executeUpdate();
    }
  }

  static void raiseVersion(Connection connection, UUID pack) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.signing_pack SET version = version + 1 WHERE id = ?")) {
      change.setObject(1, pack);
      change.executeUpdate();
    }
  }

  /**
   * Nothing when the practice can start so many Requests now, or else the moment when it can. Only
   * those count that somebody of it prepared, so that nobody can use them up from outside.
   *
   * @param limit in 24 hours, never less than the number of new ones
   */
  static Optional<Instant> waitUntil(Connection connection, Instant now, int limit, int more)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT r.created_at FROM transfers.request r
            WHERE r.created_at > ? AND EXISTS (SELECT FROM transfers.signing_pack p
              WHERE p.id = r.pack_id AND p.prepared_by IS NOT NULL)
            ORDER BY r.created_at DESC OFFSET ? LIMIT 1\
            """)) {
      question.setObject(1, now.minus(DAY).atOffset(ZoneOffset.UTC));
      question.setInt(2, limit - more);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(answer.getObject(1, OffsetDateTime.class).toInstant().plus(DAY))
            : Optional.empty();
      }
    }
  }
}
