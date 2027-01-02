package com.filesacross.transfers.requests;

import com.filesacross.core.access.Grants.EndReason;
import com.filesacross.core.access.LinkKeys;
import com.filesacross.transfers.requests.FormProgress.Emailed;
import com.filesacross.transfers.requests.FormProgress.FormLinkState;
import com.filesacross.transfers.requests.SigningPack.EmailedTo;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Forms that were emailed, each with the address that somebody of the practice typed. */
final class FormEmailRows {

  private static final Duration DAY = Duration.ofDays(1);

  /** One that still works is the last one, also when the clock was set back since. */
  private static final String NEWEST =
      "ORDER BY g.ended_at IS NULL DESC, f.made_at DESC, f.grant_id DESC LIMIT 1";

  private FormEmailRows() {}

  /**
   * @param lastDay that the email names
   */
  static void add(
      Connection connection,
      UUID grant,
      UUID pack,
      String address,
      UUID person,
      Instant now,
      LocalDate lastDay)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.form_email (grant_id, pack_id, address, sent_by, made_at, last_day)
            VALUES (?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, grant);
      change.setObject(2, pack);
      change.setString(3, address);
      change.setObject(4, person);
      change.setObject(5, now.atOffset(ZoneOffset.UTC));
      change.setObject(6, lastDay);
      change.executeUpdate();
    }
  }

  /** The signer or the patient's email is another one now, so nobody offers these addresses. */
  static void outdate(Connection connection, UUID pack) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.form_email SET is_outdated = true WHERE pack_id = ? AND NOT is_outdated")) {
      change.setObject(1, pack);
      change.executeUpdate();
    }
  }

  /** What one of them says, and where it goes. */
  record Letter(String address, LocalDate lastDay) {}

  static Letter letter(Connection connection, UUID grant) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT address, last_day FROM transfers.form_email WHERE grant_id = ?")) {
      question.setObject(1, grant);
      try (var answer = question.executeQuery()) {
        answer.next();
        return new Letter(answer.getString(1), answer.getObject(2, LocalDate.class));
      }
    }
  }

  /** The link of the newest one, or null when none was emailed. */
  static UUID newest(Connection connection, UUID pack) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT f.grant_id
            FROM transfers.form_email f JOIN core.access_grant g ON g.id = f.grant_id
            WHERE f.pack_id = ? \
            """
                + NEWEST)) {
      question.setObject(1, pack);
      try (var answer = question.executeQuery()) {
        return answer.next() ? answer.getObject(1, UUID.class) : null;
      }
    }
  }

  /** Where the newest one went. Whoever is shown this is recorded. */
  static OpenedRequest.LastEmail address(Connection connection, UUID pack) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT f.grant_id, f.address, f.problem IS NULL AND NOT f.is_outdated
            FROM transfers.form_email f JOIN core.access_grant g ON g.id = f.grant_id
            WHERE f.pack_id = ? \
            """
                + NEWEST)) {
      question.setObject(1, pack);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? new OpenedRequest.LastEmail(
                answer.getObject(1, UUID.class), answer.getString(2), answer.getBoolean(3))
            : null;
      }
    }
  }

  /** The one whose link was used to sign, or null. As above. */
  static EmailedTo signed(Connection connection, UUID pack) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT f.address, f.made_at, p.name
            FROM transfers.form_email f JOIN core.access_grant g ON g.id = f.grant_id
              LEFT JOIN core.person p ON p.id = f.sent_by
            WHERE f.pack_id = ? AND g.end_reason = 'SIGNED'\
            """)) {
      question.setObject(1, pack);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? new EmailedTo(
                answer.getString(1),
                answer.getObject(2, OffsetDateTime.class).toInstant(),
                answer.getString(3))
            : null;
      }
    }
  }

  /**
   * What became of the newest one.
   *
   * @param canBeSigned whether its link would open the form
   */
  static Optional<Emailed> newest(
      Connection connection, UUID pack, boolean canBeSigned, Instant now) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT f.grant_id, f.made_at, p.name, f.problem, g.opened_at IS NOT NULL, g.end_reason,
              EXISTS (SELECT FROM core.visitor_session s WHERE s.grant_id = g.id AND s.ends_at > ?)
            FROM transfers.form_email f JOIN core.access_grant g ON g.id = f.grant_id
              LEFT JOIN core.person p ON p.id = f.sent_by
            WHERE f.pack_id = ? \
            """
                + NEWEST)) {
      question.setObject(1, now.atOffset(ZoneOffset.UTC));
      question.setObject(2, pack);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return Optional.empty();
        }
        var grant = answer.getObject(1, UUID.class);
        var time = FormLinkTime.of(connection, grant, now);
        var isOpened = answer.getBoolean(5);
        var reason = Known.of(EndReason.class, answer.getString(6));
        var problem = Known.of(FormEmailProblem.class, answer.getString(4));
        // Whoever opened the link has the email. Only that they don't want it still matters then.
        var isOld = isOpened && problem != FormEmailProblem.COMPLAINT;
        return Optional.of(
            new Emailed(
                grant,
                answer.getObject(2, OffsetDateTime.class).toInstant(),
                answer.getString(3),
                time.lastDay(now),
                reason == null && canBeSigned && time.endsSoon(now),
                reason == null
                    ? stateOf(isOpened, answer.getBoolean(7), canBeSigned, time.isOver(now))
                    : stateOf(reason),
                reason == EndReason.SIGNED || isOld ? null : problem));
      }
    }
  }

  /**
   * @param isOpenNow whether somebody has the form open. They can go on also when the time of the
   *     link is over
   */
  private static FormLinkState stateOf(
      boolean isOpened, boolean isOpenNow, boolean canBeSigned, boolean isOver) {
    if (canBeSigned && isOpenNow) {
      return FormLinkState.OPENED;
    }
    if (isOver) {
      return FormLinkState.ENDED;
    }
    if (!canBeSigned) {
      return FormLinkState.BLOCKED;
    }
    return isOpened ? FormLinkState.OPENED : FormLinkState.SENT;
  }

  private static FormLinkState stateOf(EndReason reason) {
    return switch (reason) {
      case SIGNED -> FormLinkState.SIGNED;
      case WRONG_ANSWERS -> FormLinkState.LOCKED;
      case RETURNED -> FormLinkState.RETURNED;
      case CHANGED, SIGNED_ON_PAPER -> FormLinkState.CHANGED;
      case ACCESS_ENDED -> FormLinkState.ACCESS_ENDED;
      case UNUSED, REPLACED, TIMED_OUT, LEFT, OTHER_CODE, NOT_POSSIBLE -> FormLinkState.ENDED;
    };
  }

  /**
   * Nothing when the practice can email another form now, or else the moment when it can. One that
   * never left counts too.
   *
   * @param address only those that went there, or null for all
   * @param limit in 24 hours, for all forms together
   */
  static Optional<Instant> waitUntil(Connection connection, Instant now, String address, int limit)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT made_at FROM transfers.form_email
            WHERE made_at > ? AND (?::text IS NULL OR address = ?)
            ORDER BY made_at DESC OFFSET ? LIMIT 1\
            """)) {
      question.setObject(1, now.minus(DAY).atOffset(ZoneOffset.UTC));
      question.setString(2, address);
      question.setString(3, address);
      question.setInt(4, limit - 1);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(answer.getObject(1, OffsetDateTime.class).toInstant().plus(DAY))
            : Optional.empty();
      }
    }
  }

  /**
   * Whether somebody marked a form from this practice as spam there, whichever form it was, and
   * also when that form was deleted since.
   *
   * @param hashes of the address, as {@link LinkKeys#hashesOfAddress} makes them
   */
  static boolean isRefused(Connection connection, List<byte[]> hashes) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT EXISTS (SELECT FROM transfers.form_spam_report WHERE address_hash = ANY (?))\
            """)) {
      question.setArray(1, connection.createArrayOf("bytea", hashes.toArray(new byte[0][])));
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getBoolean(1);
      }
    }
  }

  /**
   * @param hash of the address where it was marked as spam
   */
  static void refuse(Connection connection, byte[] hash, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.form_spam_report (address_hash, reported_at) VALUES (?, ?)
            ON CONFLICT DO NOTHING\
            """)) {
      change.setBytes(1, hash);
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /**
   * Only for the email of this link, whatever was sent since.
   *
   * @return false when it is no news, because as much or more was known
   */
  static boolean saveProblem(
      Connection connection, UUID grant, FormEmailProblem problem, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.form_email SET problem = ?, problem_at = ?
            WHERE grant_id = ? AND (problem IS NULL OR problem = ANY (?))\
            """)) {
      change.setString(1, problem.name());
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      change.setObject(3, grant);
      change.setArray(4, connection.createArrayOf("text", saysLess(problem)));
      return change.executeUpdate() == 1;
    }
  }

  private static Object[] saysLess(FormEmailProblem problem) {
    return Arrays.stream(FormEmailProblem.values())
        .filter(other -> other.compareTo(problem) < 0)
        .map(Enum::name)
        .toArray();
  }
}
