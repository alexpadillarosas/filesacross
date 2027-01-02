package com.filesacross.transfers.requests;

import com.filesacross.core.details.AustralianState;
import com.filesacross.core.email.EmailState;
import com.filesacross.transfers.directory.Addresses;
import com.filesacross.transfers.directory.Directory;
import com.filesacross.transfers.directory.DirectoryEntry;
import com.filesacross.transfers.requests.RequestPage.Place;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** What is read of Requests for the lists and for the page of one. */
final class RequestRows {

  /**
   * SQL: when the link of the Request "r" was locked. Only while Staff can do something about it:
   * the Old Practice still has something to do, the link isn't over at the moment of the parameter,
   * and it went to the address that is confirmed now, with the same confirmation.
   */
  static final String LOCKED_AT =
      """
      CASE WHEN r.status IN ('SENT', 'OPENED', 'CANNOT_UPLOAD', 'BEING_CHECKED') THEN (
        SELECT g.locked_at FROM core.access_grant g, (SELECT ?::timestamptz AS moment) now
        WHERE g.subject_id = r.id AND g.purpose = 'UPLOAD' AND g.ended_at IS NULL
          AND g.locked_at IS NOT NULL
          AND (core.end_with_stops(g.made_at, g.expires_at, moment, g.basis) > moment OR %s)
          AND EXISTS (SELECT FROM transfers.directory_address a
            WHERE a.entry_id = r.entry_id AND a.mark = r.sent_mark AND %s)) END\
      """
          .formatted(
              Finishing.sql(
                  "core.end_with_stops(g.made_at, g.expires_at, moment, g.basis)", "moment"),
              Addresses.IS_IN_USE);

  /** SQL: whether one of these two reasons keeps the address of the Request "r" from being used. */
  private static final String IS_HELD_UP =
      """
      EXISTS (
        SELECT FROM transfers.directory_address a JOIN transfers.directory_entry d ON d.id = a.entry_id
        WHERE a.entry_id = r.entry_id AND a.mark = r.sent_mark
          AND (d.needs_approval AND d.same_as IS NULL AND NOT d.is_rejected
            OR a.entry_id IN (%s) AND %s))\
      """
          .formatted(Addresses.ON_HOLD, Addresses.IS_IN_USE);

  /**
   * SQL: whether the link of the Request "r" waits, at the moment of both parameters: because its
   * Old Practice may be there twice, or because somebody wants to replace the address. In the order
   * of {@link LinkConditions}: one that is over or locked says that instead.
   */
  private static final String ON_HOLD =
      """
      r.status IN ('SENT', 'OPENED', 'CANNOT_UPLOAD', 'BEING_CHECKED') AND %s
        AND EXISTS (SELECT FROM core.access_grant g, (SELECT ?::timestamptz AS moment) now
          WHERE g.subject_id = r.id AND g.purpose = 'UPLOAD' AND g.ended_at IS NULL
            AND g.locked_at IS NULL
            AND core.end_with_stops(g.made_at, g.expires_at, moment, g.basis) > moment)\
      """
          .formatted(IS_HELD_UP);

  /** The same for one Request. When there is none, the database does the same work. */
  static boolean isOnHold(Connection connection, UUID request, Instant now) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT EXISTS (SELECT FROM transfers.request r WHERE r.id = ? AND " + ON_HOLD + ")")) {
      question.setObject(1, request);
      question.setObject(2, now.atOffset(ZoneOffset.UTC));
      question.setObject(3, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getBoolean(1);
      }
    }
  }

  /**
   * SQL: the {@link AddressNews} about the Request "r" at the moment of the parameter, asked of the
   * address each time and never copied. What comes first says why nobody can send now. Also for one
   * that was refused, because it can be sent again.
   */
  static final String ADDRESS_NEWS =
      """
      CASE WHEN r.status IN ('SENT', 'OPENED', 'CANNOT_UPLOAD', 'REFUSED', 'BEING_CHECKED') THEN (
        SELECT CASE WHEN NOT (%s) THEN 'STOPPED'
          WHEN a.entry_id IN (%s) THEN 'PROPOSED'
          WHEN a.mark = r.sent_mark THEN NULL
          WHEN transfers.is_confirmed_again(r.sent_mark, a.mark) THEN 'CONFIRMED_AGAIN'
          ELSE 'REPLACED' END
        FROM transfers.directory_address a WHERE a.entry_id = r.entry_id) END\
      """
          .formatted(Addresses.IS_IN_USE, Addresses.ON_HOLD);

  /**
   * SQL: whether nothing but its address kept the Request "r" of the pack "p" from being sent
   * again. As {@link SendingConditions} and {@link SigningPack#missing}, for a whole list at once.
   * What the gate asks of the practice isn't in it, because that is so for all of them.
   */
  private static final String HAS_THE_REST =
      """
      r.status <> 'BEING_CHECKED' AND r.sending_at IS NULL
        AND (EXISTS (SELECT FROM transfers.paper_form f WHERE f.request_id = r.id)
          OR EXISTS (SELECT FROM transfers.signed_recipient n
            WHERE (n.pack_id, n.entry_id) = (r.pack_id, coalesce(r.named_as, r.entry_id))))
        AND NOT EXISTS (SELECT FROM transfers.directory_entry d WHERE d.id = r.entry_id AND d.needs_approval)
        AND EXISTS (SELECT FROM transfers.patient_check k WHERE k.pack_id = p.id AND k.state = 'RECORDED')
        AND (NOT p.someone_else_signs
          OR EXISTS (SELECT FROM transfers.signer s JOIN transfers.signer_check k USING (pack_id)
            WHERE s.pack_id = p.id
              AND NOT EXISTS (SELECT FROM transfers.paper_form f WHERE f.request_id = r.id))
          OR EXISTS (SELECT FROM transfers.paper_signer_check k WHERE k.request_id = r.id))\
      """;

  /**
   * SQL: {@link SigningPack#twice(SigningPack.Request)} for the Request "r". It asks only for the
   * entries of the same Old Practice, which an index finds, and never reads the whole form.
   */
  private static final String IS_TWICE =
      """
      r.status NOT IN ('COMPLETE', 'CLOSED') AND EXISTS (
        SELECT FROM transfers.request o
        WHERE o.pack_id = r.pack_id AND o.id <> r.id AND o.status <> 'CLOSED'
          AND o.entry_id = ANY (ARRAY(
            SELECT e.id FROM transfers.directory_entry d JOIN transfers.directory_entry e
              ON e.id = coalesce(d.same_as, d.id) OR e.same_as = coalesce(d.same_as, d.id)
            WHERE d.id = r.entry_id)))\
      """;

  /**
   * SQL: the newest reminder that left with the last link of the Request "r", when nothing says
   * that it didn't arrive. {@link ReminderRows} has those that never left.
   */
  private static final String REMINDED =
      """
      SELECT CASE WHEN n.state IN ('SENT', 'DELIVERED', 'DELAYED') THEN n.%%s END FROM (
        SELECT e.id, %s AS state, m.made_on FROM transfers.request_reminder m
          JOIN core.email e ON e.about_id = m.id AND e.template = 'REQUEST_REMINDER' AND e.state = 'SENT'
        WHERE m.grant_id = (SELECT g.id FROM core.access_grant g
          WHERE g.subject_id = r.id AND g.purpose = 'UPLOAD' ORDER BY g.made_at DESC, g.id DESC LIMIT 1)) n
      WHERE n.state <> 'NOT_TRIED' ORDER BY n.id DESC LIMIT 1\
      """
          .formatted(EmailState.SQL);

  /**
   * SQL: the {@link EmailState} of the email that brought the Request "r". It is gone when
   * something about the Request changed before it could leave.
   */
  private static final String FIRST_EMAIL =
      """
      coalesce((SELECT %s FROM core.email e
        WHERE e.about_id = r.id AND e.template = 'REQUEST' ORDER BY e.id DESC LIMIT 1), 'FAILED')\
      """
          .formatted(EmailState.SQL);

  /**
   * SQL: what the lists and the page say about the emails of the Request "r". When the first one
   * never arrived and a reminder has left with the same link, it is the state of that reminder.
   * Without the OFFSET, PostgreSQL looks for the first email twice in each row.
   */
  static final String EMAIL_STATE =
      """
      (SELECT CASE WHEN f.state IN ('FAILED', 'NOT_TRIED') THEN coalesce((%s), f.state) ELSE f.state END
        FROM (SELECT %s AS state OFFSET 0) f)\
      """
          .formatted(REMINDED.formatted("state"), FIRST_EMAIL);

  /** SQL: the day of that reminder, or null when the state is that of the first email. */
  static final String REMINDED_ON =
      """
      (SELECT CASE WHEN f.state IN ('FAILED', 'NOT_TRIED') THEN (%s) END FROM (SELECT %s AS state OFFSET 0) f)\
      """
          .formatted(REMINDED.formatted("made_on"), FIRST_EMAIL);

  /**
   * SQL: when the time of the newest link of the Request "r" is over, at the moment of the first
   * and the third parameter. It is there from the time on at which {@link LinkDeadlines} tells the
   * practice, by the same rule: not before the second parameter says so, for a short life halfway,
   * and not while the day still moves. Nothing once whoever began in time still finishes. Only few
   * links come so far, so the rest is asked only for those.
   */
  private static final String LINK_END =
      """
      CASE WHEN %s AND r.sending_at IS NULL THEN (
        SELECT e.real_end
        FROM (SELECT ?::timestamptz AS moment, ?::timestamptz AS latest) now
          CROSS JOIN LATERAL (SELECT * FROM (SELECT n.made_at, n.expires_at, n.ended_at, n.basis
              FROM core.access_grant n WHERE n.subject_id = r.id AND n.purpose = 'UPLOAD'
              ORDER BY n.made_at DESC, n.ended_at DESC NULLS FIRST LIMIT 1) one
            WHERE one.expires_at <= latest OFFSET 0) g
          CROSS JOIN LATERAL (
            SELECT core.end_with_stops(g.made_at, g.expires_at, moment, g.basis) AS real_end OFFSET 0) e
        WHERE CASE WHEN e.real_end <= moment THEN g.ended_at IS NOT NULL OR NOT %s
          ELSE e.real_end <= latest AND %s AND NOT %s END) END\
      """
          .formatted(
              LinkDeadlines.CAN_EXPIRE_SQL,
              Finishing.sql("e.real_end", "moment"),
              LinkDeadlines.IS_HALFWAY_SQL,
              IS_HELD_UP);

  private static final String SELECT =
      """
      SELECT r.id, r.reference, p.patient_name, r.entry_id, r.status, r.closed_reason,
        r.status_since, p.appointment_date, r.created_at, r.sending_at IS NOT NULL,
        CASE WHEN r.status = 'SENT' THEN %s END,
        (%s) IS NOT NULL, %s,
        EXISTS (SELECT FROM transfers.request_note n WHERE n.request_id = r.id), %s,
        %s, r.named_as, %s,
        CASE WHEN r.status IN ('SENT', 'OPENED') THEN r.paused_until END, %s,
        %s, t.id, t.name, t.suburb, r.pack_id
      FROM transfers.request r JOIN transfers.signing_pack p ON p.id = r.pack_id
        LEFT JOIN transfers.typed_recipient t ON (t.pack_id, t.id) = (r.pack_id, r.typed_id)
      """
          .formatted(
              EMAIL_STATE,
              LOCKED_AT,
              ON_HOLD,
              ADDRESS_NEWS,
              HAS_THE_REST,
              IS_TWICE,
              ReminderRows.STILL_ASKED_ON,
              LINK_END);

  /** The two conditions of the status are those of the indexes. */
  private static final String OPEN =
      SELECT
          + """
          CROSS JOIN LATERAL (SELECT CASE WHEN p.appointment_date >= ? THEN p.appointment_date
            ELSE 'infinity' END AS coming) c
          WHERE r.status NOT IN ('COMPLETE', 'CLOSED')
            AND (?::uuid IS NULL
              OR (c.coming, r.created_at, r.id) > (coalesce(?, 'infinity'::date), ?, ?))
          ORDER BY c.coming, r.created_at, r.id LIMIT ?\
          """;

  private static final String FINISHED =
      SELECT
          + """
          WHERE r.status IN ('COMPLETE', 'CLOSED')
            AND (?::uuid IS NULL OR (r.status_since, r.id) < (?, ?))
          ORDER BY r.status_since DESC, r.id DESC LIMIT ?\
          """;

  private RequestRows() {}

  /**
   * @param now for links whose time is over
   * @param zone of the practice
   * @param day for which an appointment is coming or past
   * @param after or null for the beginning
   * @param most how many
   */
  static RequestPage open(
      Connection connection,
      Instant now,
      ZoneId zone,
      LocalDate today,
      LocalDate day,
      Place after,
      int most)
      throws SQLException {
    return page(connection, openRows(connection, now, zone, today, day, after, most + 1), most);
  }

  /**
   * The first part of the open ones, and all of them, from the same moment.
   *
   * @param all in the same order. Empty when there are too many
   */
  record Whole(RequestPage first, List<ListedRequest> all, boolean isTooMany) {}

  /**
   * @param most in the first part
   * @param limit of all
   */
  static Whole whole(
      Connection connection, Instant now, ZoneId zone, LocalDate today, int most, int limit)
      throws SQLException {
    var rows = openRows(connection, now, zone, today, today, null, limit + 1);
    if (rows.size() > limit) {
      return new Whole(page(connection, rows, most), List.of(), true);
    }
    var all = shown(connection, rows);
    return new Whole(
        new RequestPage(
            all.subList(0, Math.min(all.size(), most)),
            rows.size() > most ? rows.get(most - 1).place() : null,
            List.of(),
            null,
            null),
        all,
        false);
  }

  private static List<Row> openRows(
      Connection connection,
      Instant now,
      ZoneId zone,
      LocalDate today,
      LocalDate day,
      Place after,
      int most)
      throws SQLException {
    try (var question = connection.prepareStatement(OPEN)) {
      setMoments(connection, question, now);
      question.setObject(8, day);
      question.setObject(9, idOf(after), java.sql.Types.OTHER);
      question.setObject(10, after == null ? null : after.appointment(), java.sql.Types.DATE);
      question.setObject(11, sinceOf(after), java.sql.Types.TIMESTAMP_WITH_TIMEZONE);
      question.setObject(12, idOf(after), java.sql.Types.OTHER);
      question.setInt(13, most);
      return rows(question, now, zone, today, day, true);
    }
  }

  /** The seven parameters that {@link #SELECT} begins with. */
  private static void setMoments(Connection connection, PreparedStatement question, Instant now)
      throws SQLException {
    for (var place = 1; place <= 5; place++) {
      question.setObject(place, now.atOffset(ZoneOffset.UTC));
    }
    question.setObject(6, LinkDeadlines.warnedUntil(connection, now).atOffset(ZoneOffset.UTC));
    question.setObject(7, now.atOffset(ZoneOffset.UTC));
  }

  /** As above. */
  static RequestPage finished(
      Connection connection, Instant now, ZoneId zone, LocalDate today, Place after, int most)
      throws SQLException {
    try (var question = connection.prepareStatement(FINISHED)) {
      setMoments(connection, question, now);
      question.setObject(8, idOf(after), java.sql.Types.OTHER);
      question.setObject(9, sinceOf(after), java.sql.Types.TIMESTAMP_WITH_TIMEZONE);
      question.setObject(10, idOf(after), java.sql.Types.OTHER);
      question.setInt(11, most + 1);
      return page(connection, rows(question, now, zone, today, today, false), most);
    }
  }

  /**
   * Those with these IDs, as the lists show them. One that is gone is left out.
   *
   * @param ids of this practice
   */
  static Map<UUID, ListedRequest> withIds(
      Connection connection, Instant now, ZoneId zone, LocalDate today, List<UUID> ids)
      throws SQLException {
    try (var question = connection.prepareStatement(SELECT + " WHERE r.id = ANY (?)")) {
      setMoments(connection, question, now);
      question.setArray(8, connection.createArrayOf("uuid", ids.toArray()));
      return shown(connection, rows(question, now, zone, today, today, true)).stream()
          .collect(Collectors.toMap(ListedRequest::id, Function.identity()));
    }
  }

  private static UUID idOf(Place place) {
    return place == null ? null : place.id();
  }

  private static OffsetDateTime sinceOf(Place place) {
    return place == null ? null : place.since().atOffset(ZoneOffset.UTC);
  }

  /**
   * @param entry or null, when its Patient only wrote which Old Practice it is
   * @param typed that one, or null
   * @param namedAs the entry that its form names, when that is another one, or null
   * @param make with both, which are read apart
   */
  private record Row(
      UUID entry,
      DirectoryEntry typed,
      UUID namedAs,
      Place place,
      BiFunction<DirectoryEntry, DirectoryEntry, ListedRequest> make) {}

  private static List<Row> rows(
      PreparedStatement question,
      Instant now,
      ZoneId zone,
      LocalDate today,
      LocalDate day,
      boolean isOpen)
      throws SQLException {
    var rows = new ArrayList<Row>();
    try (var answer = question.executeQuery()) {
      while (answer.next()) {
        var id = answer.getObject(1, UUID.class);
        var reference = answer.getString(2);
        var patient = answer.getString(3);
        var status = Known.of(Status.class, answer.getString(5));
        var reason = Known.of(ClosedReason.class, answer.getString(6));
        var since = answer.getObject(7, OffsetDateTime.class).toInstant();
        var appointment = answer.getObject(8, LocalDate.class);
        var isAboutToLeave = answer.getBoolean(10);
        var email = Known.of(EmailState.class, answer.getString(11));
        var isLocked = answer.getBoolean(12);
        var isOnHold = answer.getBoolean(13);
        var hasNotes = answer.getBoolean(14);
        var addressNews = Known.of(AddressNews.class, answer.getString(15));
        var isToSendAgain =
            addressNews != null && addressNews.isAddressRight() && answer.getBoolean(16);
        var isTwice = answer.getBoolean(18);
        var pausedUntil = answer.getObject(19, LocalDate.class);
        var askedOn = answer.getObject(20, LocalDate.class);
        var linkEnd = momentOf(answer.getObject(21, OffsetDateTime.class));
        var pack = answer.getObject(25, UUID.class);
        var isComing = isOpen && appointment != null && !appointment.isBefore(day);
        rows.add(
            new Row(
                answer.getObject(4, UUID.class),
                PackRows.typed(answer, 22),
                answer.getObject(17, UUID.class),
                new Place(
                    day,
                    isComing ? appointment : null,
                    isOpen ? answer.getObject(9, OffsetDateTime.class).toInstant() : since,
                    id),
                (oldPractice, namedAs) ->
                    new ListedRequest(
                        id,
                        pack,
                        reference,
                        patient,
                        oldPractice,
                        namedAs,
                        status,
                        reason,
                        since,
                        days(since, zone, today),
                        appointment,
                        isAboutToLeave,
                        email,
                        isLocked,
                        isOnHold,
                        hasNotes,
                        addressNews,
                        isToSendAgain,
                        isTwice,
                        whileAhead(pausedUntil, oldPractice, now),
                        askedOn,
                        linkEnd == null ? null : LocalDate.ofInstant(linkEnd, zone),
                        linkEnd != null && !linkEnd.isAfter(now))));
      }
    }
    return rows;
  }

  private static Instant momentOf(OffsetDateTime stored) {
    return stored == null ? null : stored.toInstant();
  }

  /** The day of a pause that still lasts, by the calendar of the Old Practice, or null. */
  private static LocalDate whileAhead(
      LocalDate pausedUntil, DirectoryEntry oldPractice, Instant now) {
    if (pausedUntil == null) {
      return null;
    }
    var there = ZoneId.of(oldPractice.state().usualTimeZone());
    return ReminderPlans.isAhead(pausedUntil, LocalDate.ofInstant(now, there)) ? pausedUntil : null;
  }

  /**
   * @param rows one more than fit in the part when there are others after it
   */
  private static RequestPage page(Connection connection, List<Row> rows, int most)
      throws SQLException {
    var shown = rows.subList(0, Math.min(rows.size(), most));
    return new RequestPage(
        shown(connection, shown),
        rows.size() > most ? shown.getLast().place() : null,
        List.of(),
        null,
        null);
  }

  private static List<ListedRequest> shown(Connection connection, List<Row> rows)
      throws SQLException {
    var entries =
        Directory.entries(
            connection,
            rows.stream()
                .flatMap(row -> Stream.of(row.entry(), row.namedAs()))
                .filter(Objects::nonNull)
                .collect(Collectors.toSet()));
    return rows.stream()
        .map(row ->
            row.make()
                .apply(
                    row.entry() == null ? row.typed() : entries.get(row.entry()),
                    entries.get(row.namedAs())))
        .toList();
  }

  /**
   * By the calendar and not by 24 hours, so what began just before midnight is a day old after it.
   */
  static long days(Instant since, ZoneId zone, LocalDate today) {
    return Math.max(0, ChronoUnit.DAYS.between(LocalDate.ofInstant(since, zone), today));
  }

  /** It never changes, so it can be read before anything is held. */
  static Optional<UUID> packOf(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT pack_id FROM transfers.request WHERE id = ?")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(answer.getObject(1, UUID.class)) : Optional.empty();
      }
    }
  }

  /** Whether the practice must still check one of this pack that came from its public page. */
  static boolean isAnyFromWebsite(Connection connection, UUID pack) throws SQLException {
    return isFromWebsite(connection, "pack_id", pack);
  }

  /** The same for one Request. Nothing of it can be sent before that. */
  static boolean isFromWebsite(Connection connection, UUID request) throws SQLException {
    return isFromWebsite(connection, "id", request);
  }

  private static boolean isFromWebsite(Connection connection, String column, UUID id)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT FROM transfers.request WHERE %s = ? AND status = 'NEW_FROM_WEBSITE' LIMIT 1"
                .formatted(column))) {
      question.setObject(1, id);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /**
   * As above, but it isn't for ever: {@link RequestLifecycle#moveTo} can give it another one. That
   * holds the practice, so it stays the same for whoever does so too, and it never moves once it
   * was sent. Nothing for one whose Patient only wrote which Old Practice it is, which is never
   * sent.
   */
  static Optional<UUID> entryOf(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT entry_id FROM transfers.request WHERE id = ?")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.ofNullable(answer.getObject(1, UUID.class))
            : Optional.empty();
      }
    }
  }

  /**
   * The entry that its Signed Form names. It is another one than above when that was merged after
   * the signature, and that of the written words when its Patient didn't choose one.
   *
   * @param request one of this practice
   */
  static UUID entryOnForm(Connection connection, UUID request) throws SQLException {
    return UUID.fromString(textOf(connection, request, "coalesce(named_as, typed_id, entry_id)"));
  }

  /**
   * Null when only a later release knows it. Whoever wants it to stay so holds the pack.
   *
   * @param request one of this practice
   */
  static Status statusOf(Connection connection, UUID request) throws SQLException {
    return Known.of(Status.class, textOf(connection, request, "status"));
  }

  /** Why it is closed, or null. Also when only a later release knows it. */
  static ClosedReason closedReasonOf(Connection connection, UUID request) throws SQLException {
    return Known.of(ClosedReason.class, textOf(connection, request, "closed_reason"));
  }

  /**
   * Whether somebody pressed "Send" and it hasn't left. Whoever wants it to stay so holds the pack.
   */
  static boolean isAboutToLeave(Connection connection, UUID request) throws SQLException {
    return textOf(connection, request, "sending_at") != null;
  }

  /** When it got the status that it has. */
  static Instant sinceOf(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT status_since FROM transfers.request WHERE id = ?")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getObject(1, OffsetDateTime.class).toInstant();
      }
    }
  }

  /** For people, such as 7KQ-4TX. It never changes. */
  static String referenceOf(Connection connection, UUID request) throws SQLException {
    return textOf(connection, request, "reference");
  }

  /** The address that it went to last, or null. */
  static String sentToOf(Connection connection, UUID request) throws SQLException {
    return textOf(connection, request, "sent_to");
  }

  /** Of the address when it was sent the last time, or null. See {@link Addresses#markOf}. */
  static UUID markOf(Connection connection, UUID request) throws SQLException {
    var mark = textOf(connection, request, "sent_mark");
    return mark == null ? null : UUID.fromString(mark);
  }

  /**
   * A pause of its reminders as it is stored, whatever the status is.
   *
   * @param until the day at the Old Practice on which they go on
   * @param reason in the words of Staff, or null
   * @param isAhead whether it still lasts, by the calendar there
   */
  record Pause(LocalDate until, String reason, boolean isAhead) {

    /** Never the reason, because this can get into a log. */
    @Override
    public String toString() {
      return "Pause " + until;
    }
  }

  static Optional<Pause> pauseOf(Connection connection, UUID request, Instant now)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT r.paused_until, r.pause_reason, e.state
            FROM transfers.request r JOIN transfers.directory_entry e ON e.id = r.entry_id
            WHERE r.id = ? AND r.paused_until IS NOT NULL\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return Optional.empty();
        }
        var until = answer.getObject(1, LocalDate.class);
        var there = ZoneId.of(AustralianState.valueOf(answer.getString(3)).usualTimeZone());
        return Optional.of(
            new Pause(
                until,
                answer.getString(2),
                ReminderPlans.isAhead(until, LocalDate.ofInstant(now, there))));
      }
    }
  }

  private static String textOf(Connection connection, UUID request, String column)
      throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT " + column + " FROM transfers.request WHERE id = ?")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getString(1);
      }
    }
  }

  /** Null when Staff said nothing, or something that only a later release knows. */
  static StaffClosing closing(String choice, String note) {
    var known = Known.of(CloseChoice.class, choice);
    return known == null ? null : new StaffClosing(known, note);
  }

  /**
   * @param since when it got its status
   * @param why what Staff said when they closed it, or null
   * @param version another one after each change of its row
   */
  record Found(UUID pack, Instant since, Instant createdAt, StaffClosing why, String version) {}

  /** It stays there until the transaction ends, and everything about it can change meanwhile. */
  static Optional<Found> hold(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT pack_id, status_since, created_at, closed_choice, closed_note, xmin::text
            FROM transfers.request WHERE id = ? FOR KEY SHARE\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return Optional.empty();
        }
        return Optional.of(
            new Found(
                answer.getObject(1, UUID.class),
                answer.getObject(2, OffsetDateTime.class).toInstant(),
                answer.getObject(3, OffsetDateTime.class).toInstant(),
                closing(answer.getString(4), answer.getString(5)),
                answer.getString(6)));
      }
    }
  }

  /** All of a SigningPack, as above. */
  static List<UUID> holdAll(Connection connection, UUID pack) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT id FROM transfers.request WHERE pack_id = ? ORDER BY id FOR KEY SHARE")) {
      question.setObject(1, pack);
      try (var answer = question.executeQuery()) {
        var ids = new ArrayList<UUID>();
        while (answer.next()) {
          ids.add(answer.getObject(1, UUID.class));
        }
        return ids;
      }
    }
  }
}
