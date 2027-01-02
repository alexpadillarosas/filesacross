package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.details.AustralianState;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.files.RefusedFiles;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.ReleasedFiles;
import com.filesacross.transfers.directory.Addresses;
import com.filesacross.transfers.directory.Calls;
import com.filesacross.transfers.directory.Directory;
import com.filesacross.transfers.directory.DirectoryEntry;
import com.filesacross.transfers.requests.RequestPage.Place;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** What is read of Requests for the lists and for the page of one. */
final class RequestRows {

  /**
   * SQL: when the link of the Request "r" was locked. Only while Staff can do something about it:
   * the Old Practice still has something to do, or can add a missing file, the link isn't over at
   * the moment of the parameter, and it went to the address that is confirmed now, with the same
   * confirmation.
   */
  static final String LOCKED_AT =
      """
      CASE WHEN r.status IN ('SENT', 'OPENED', 'CANNOT_UPLOAD', 'BEING_CHECKED', 'RECEIVED') THEN (
        SELECT g.locked_at FROM core.access_grant g, (SELECT ?::timestamptz AS moment) now
        WHERE g.subject_id = r.id AND g.purpose = 'UPLOAD' AND g.ended_at IS NULL
          AND g.locked_at IS NOT NULL
          AND (r.status <> 'RECEIVED' OR g.adding_from IS NOT NULL)
          AND (%s > moment OR %s)
          AND EXISTS (SELECT FROM transfers.directory_address a
            WHERE a.entry_id = r.entry_id AND a.mark = r.sent_mark AND %s)) END\
      """
          .formatted(
              UploadLinks.END_SQL,
              Finishing.sql(UploadLinks.END_SQL, "moment"),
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
      r.status IN ('SENT', 'OPENED', 'CANNOT_UPLOAD', 'BEING_CHECKED', 'RECEIVED') AND %s
        AND EXISTS (SELECT FROM core.access_grant g, (SELECT ?::timestamptz AS moment) now
          WHERE g.subject_id = r.id AND g.purpose = 'UPLOAD' AND g.ended_at IS NULL
            AND g.locked_at IS NULL
            AND (r.status <> 'RECEIVED' OR g.adding_from IS NOT NULL)
            AND %s > moment)\
      """
          .formatted(IS_HELD_UP, UploadLinks.END_SQL);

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
   * SQL: whether nothing but its address and its status kept the Request "r" of the pack "p" from
   * being sent. As {@link SendingConditions} and {@link SigningPack#missing}, for a whole list at
   * once. What the gate asks of the practice isn't in it, because that is so for all of them.
   */
  private static final String HAS_ALL_CHECKS =
      """
      r.sending_at IS NULL
        AND (EXISTS (SELECT FROM transfers.paper_form f WHERE f.request_id = r.id)
          OR EXISTS (SELECT FROM transfers.signed_recipient n
            WHERE (n.pack_id, n.entry_id) = (r.pack_id, coalesce(r.named_as, r.entry_id))))
        AND EXISTS (SELECT FROM transfers.patient_check k WHERE k.pack_id = p.id AND k.state = 'RECORDED')
        AND (NOT p.someone_else_signs
          OR EXISTS (SELECT FROM transfers.signer s JOIN transfers.signer_check k USING (pack_id)
            WHERE s.pack_id = p.id
              AND NOT EXISTS (SELECT FROM transfers.paper_form f WHERE f.request_id = r.id))
          OR EXISTS (SELECT FROM transfers.paper_signer_check k WHERE k.request_id = r.id))\
      """;

  /** SQL: the same for one that was sent before, with what an entry needs to be used at all. */
  private static final String HAS_THE_REST =
      """
      r.status <> 'BEING_CHECKED'
        AND NOT EXISTS (SELECT FROM transfers.directory_entry d WHERE d.id = r.entry_id AND d.needs_approval)
        AND %s\
      """
          .formatted(HAS_ALL_CHECKS);

  /**
   * SQL: {@link SigningPack#twice(SigningPack.Request)} for the Request "r". It asks only for the
   * entries of the same Old Practice, which an index finds, and never reads the whole form.
   */
  static final String IS_TWICE =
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
   * and the third parameter, and then from when until when it was made without what was added. It
   * is there from the time on at which {@link LinkDeadlines} tells the practice, by the same rule:
   * not before the second parameter says so, for a short life halfway, and not while the day still
   * moves. Nothing once whoever began in time still finishes. Only few links come so far, so the
   * rest is asked only for those.
   */
  private static final String LINK_END =
      """
      CASE WHEN %s AND r.sending_at IS NULL THEN (
        SELECT ARRAY[e.real_end, g.made_at, g.expires_at]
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

  /**
   * SQL: when the Request "r" had no reminder left. The release before 5.1 left an old moment there
   * when it sent one again.
   */
  private static final String RAN_OUT_AT =
      """
      CASE WHEN r.status IN ('SENT', 'OPENED') AND r.reminders_ran_out_at IS NOT NULL
        THEN CASE WHEN r.reminders_ran_out_at >= coalesce(
          (SELECT max(s.sent_at) FROM transfers.request_sending s WHERE s.request_id = r.id),
          r.reminders_ran_out_at) THEN r.reminders_ran_out_at END END\
      """;

  /**
   * SQL: since when somebody wants to replace the address of the Request "r". It is only for the
   * key of a call, and no answer may ever say it. Few are on hold, so it is asked only for those.
   */
  private static final String HELD_SINCE =
      """
      CASE WHEN r.status IN ('SENT', 'OPENED', 'CANNOT_UPLOAD', 'REFUSED', 'BEING_CHECKED')
          AND r.entry_id IN (%s) THEN (
        SELECT max(h.found_began) FROM transfers.directory_address a
          CROSS JOIN LATERAL core.held_spans(a.mark, given.moment) h
        WHERE a.entry_id = r.entry_id AND h.found_ended = given.moment) END\
      """
          .formatted(Addresses.onHoldAt("given.moment"));

  /**
   * SQL: whether somebody of the practice phoned about the address of the Request "r", and a second
   * person must decide about that call.
   */
  private static final String IS_TO_BE_DECIDED =
      """
      CASE WHEN r.status IN ('SENT', 'OPENED', 'CANNOT_UPLOAD', 'REFUSED', 'BEING_CHECKED') THEN %s
        ELSE false END\
      """
          .formatted(Calls.isWaiting("r.entry_id"));

  /**
   * SQL: whether the Request "r" of the pack "p" waits for nothing but a decision about the address
   * of its Old Practice, which somebody else makes. As {@link #HAS_THE_REST}.
   */
  private static final String WAITS_FOR_OTHERS =
      """
      CASE WHEN r.status = 'READY_TO_SEND' THEN %s AND (
        EXISTS (SELECT FROM transfers.directory_entry d
          WHERE d.id = r.entry_id AND d.needs_approval AND d.same_as IS NULL AND NOT d.is_rejected)
        OR r.entry_id IN (%s) OR %s) ELSE false END\
      """
          .formatted(
              HAS_ALL_CHECKS, Addresses.onHoldAt("given.moment"), Calls.isWaiting("r.entry_id"));

  /** SQL: whether the practice has a file for the Request "r" that somebody can open. */
  private static final String HAS_RECORD =
      """
      CASE WHEN r.status = 'RECEIVED' THEN EXISTS (
        SELECT FROM transfers.delivery v WHERE v.request_id = r.id AND v.released_at IS NOT NULL
          AND %s) ELSE false END\
      """
          .formatted(ReleasedFiles.hasOneToOpen("v.id"));

  /**
   * SQL: how many files the practice has for the Request "r" that nobody gets any more, and that
   * nobody has asked for again since. Whoever asks for more has seen the virus on the same page.
   */
  private static final String BLOCKED =
      """
      CASE WHEN r.status = 'RECEIVED' THEN (
        SELECT coalesce(sum(%s), 0) FROM transfers.delivery v
        WHERE v.request_id = r.id AND v.released_at IS NOT NULL) ELSE 0 END\
      """
          .formatted(ReleasedFiles.countBlocked("v.id", FilesAsked.LAST_ASKED_AT));

  /**
   * SQL: the reasons of the files that seemed to be about somebody else, of the Delivery that the
   * sender works on now, sent or not. As {@link Requests#open} says it on the page.
   */
  private static final String ABOUT_ANOTHER =
      """
      CASE WHEN r.status IN ('SENT', 'OPENED', 'CANNOT_UPLOAD', 'BEING_CHECKED')
        OR r.status = 'RECEIVED' AND %s THEN ARRAY(%s) END\
      """
          .formatted(
              FilesStage.IS_FOR_ADDING,
              RefusedFiles.reasonsForStaff(
                  """
                  (SELECT v.id FROM transfers.delivery v WHERE v.request_id = r.id
                    ORDER BY v.round DESC LIMIT 1)\
                  """));

  /**
   * SQL: the number of the last time that something arrived for the Request "r", which says what
   * was left out then, too: that never changes. Only while its status doesn't change with the next
   * one.
   */
  private static final String NEWEST_ROUND =
      """
      CASE WHEN r.status = 'RECEIVED' THEN (SELECT max(v.round) FROM transfers.delivery v
        WHERE v.request_id = r.id AND v.released_at IS NOT NULL) END\
      """;

  /** SQL: when the added files were sent that are being checked, or null. */
  private static final String ADDED_AT =
      """
      CASE WHEN %s THEN (SELECT v.sent_at FROM transfers.delivery v
        WHERE v.request_id = r.id ORDER BY v.round DESC LIMIT 1) END\
      """
          .formatted(FilesStage.IS_ADDITION_CHECKED);

  private static final String SELECT =
      """
      SELECT r.id, r.reference, p.patient_name, r.entry_id, r.status, r.closed_reason,
        r.status_since, p.appointment_date, r.created_at, r.sending_at IS NOT NULL,
        CASE WHEN r.status = 'SENT' THEN %s END,
        %s, %s,
        EXISTS (SELECT FROM transfers.request_note n WHERE n.request_id = r.id), %s,
        %s, r.named_as, %s,
        CASE WHEN r.status IN ('SENT', 'OPENED') THEN r.paused_until END, %s,
        %s,
        r.pack_id, CASE WHEN r.status IN ('WAITING_FOR_SIGNATURE', 'READY_TO_SEND') THEN r.is_urgent
          ELSE coalesce(r.sent_urgent, r.is_urgent) END,
        %s, p.correction IS NOT NULL,
        (SELECT a.mark FROM transfers.directory_address a WHERE a.entry_id = r.entry_id),
        %s, r.sent_mark, %s, %s, %s, %s,
        again.until, again.reasons, later.until, later.reasons,
        r.send_by, %s, %s, t.id, t.name, t.suburb, %s, %s
      FROM transfers.request r JOIN transfers.signing_pack p ON p.id = r.pack_id
        LEFT JOIN transfers.call_again again
          ON (again.request_id, again.about) = (r.id, 'OLD_PRACTICE')
        LEFT JOIN transfers.call_again later ON (later.request_id, later.about) = (r.id, 'PATIENT')
        LEFT JOIN transfers.typed_recipient t ON (t.pack_id, t.id) = (r.pack_id, r.typed_id)
        CROSS JOIN (SELECT ?::timestamptz AS moment) given
      """
          .formatted(
              EMAIL_STATE,
              LOCKED_AT,
              ON_HOLD,
              ADDRESS_NEWS,
              HAS_THE_REST,
              IS_TWICE,
              ReminderRows.STILL_ASKED_ON,
              LINK_END,
              RAN_OUT_AT,
              HELD_SINCE,
              WAITS_FOR_OTHERS,
              PatientCalls.OPEN_ONES,
              HAS_RECORD,
              ABOUT_ANOTHER,
              IS_TO_BE_DECIDED,
              BLOCKED,
              NEWEST_ROUND,
              ADDED_AT);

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
   * @param day for which an appointment is coming or past
   * @param after or null for the beginning
   * @param most how many
   */
  static RequestPage open(
      Connection connection, Viewer viewer, LocalDate day, Place after, int most)
      throws SQLException {
    return page(connection, viewer, openRows(connection, viewer, day, after, most + 1), most);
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
  static Whole whole(Connection connection, Viewer viewer, int most, int limit)
      throws SQLException {
    var rows = openRows(connection, viewer, viewer.today(), null, limit + 1);
    if (rows.size() > limit) {
      return new Whole(page(connection, viewer, rows, most), List.of(), true);
    }
    var all = shown(connection, viewer, rows);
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

  /**
   * Every open one that waits for whoever asks, without a limit: nothing may be missing among them,
   * however many others are open. No index and no other question can say which ones those are,
   * because only {@link TaskReasons} decides it.
   */
  static List<ListedRequest> needing(Connection connection, Viewer viewer) throws SQLException {
    var rows = openRows(connection, viewer, viewer.today(), null, Integer.MAX_VALUE);
    return shown(connection, viewer, rows).stream().filter(one -> one.needs().isAction()).toList();
  }

  private static List<Row> openRows(
      Connection connection, Viewer viewer, LocalDate day, Place after, int most)
      throws SQLException {
    try (var question = connection.prepareStatement(OPEN)) {
      setMoments(connection, question, viewer);
      question.setObject(FIRST, day);
      question.setObject(FIRST + 1, idOf(after), java.sql.Types.OTHER);
      question.setObject(
          FIRST + 2, after == null ? null : after.appointment(), java.sql.Types.DATE);
      question.setObject(FIRST + 3, sinceOf(after), java.sql.Types.TIMESTAMP_WITH_TIMEZONE);
      question.setObject(FIRST + 4, idOf(after), java.sql.Types.OTHER);
      question.setInt(FIRST + 5, most);
      return rows(question, viewer, day, true);
    }
  }

  /** The place of the first parameter after those of {@link #SELECT}. */
  private static final int FIRST = 9;

  /** Those of {@link #SELECT}. */
  private static void setMoments(Connection connection, PreparedStatement question, Viewer viewer)
      throws SQLException {
    var now = viewer.now();
    for (var place = 1; place <= 5; place++) {
      question.setObject(place, now.atOffset(ZoneOffset.UTC));
    }
    question.setObject(6, LinkDeadlines.warnedUntil(connection, now).atOffset(ZoneOffset.UTC));
    question.setObject(7, now.atOffset(ZoneOffset.UTC));
    question.setObject(8, now.atOffset(ZoneOffset.UTC));
  }

  /** As above. */
  static RequestPage finished(Connection connection, Viewer viewer, Place after, int most)
      throws SQLException {
    try (var question = connection.prepareStatement(FINISHED)) {
      setMoments(connection, question, viewer);
      question.setObject(FIRST, idOf(after), java.sql.Types.OTHER);
      question.setObject(FIRST + 1, sinceOf(after), java.sql.Types.TIMESTAMP_WITH_TIMEZONE);
      question.setObject(FIRST + 2, idOf(after), java.sql.Types.OTHER);
      question.setInt(FIRST + 3, most + 1);
      return page(connection, viewer, rows(question, viewer, viewer.today(), false), most);
    }
  }

  /**
   * Those with these IDs, as the lists show them. One that is gone is left out.
   *
   * @param ids of this practice
   */
  static Map<UUID, ListedRequest> withIds(
      Connection connection, Viewer viewer, Collection<UUID> ids) throws SQLException {
    try (var question = connection.prepareStatement(SELECT + " WHERE r.id = ANY (?)")) {
      setMoments(connection, question, viewer);
      question.setArray(FIRST, connection.createArrayOf("uuid", ids.toArray()));
      return shown(connection, viewer, rows(question, viewer, viewer.today(), true)).stream()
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
   * @param unsigned its form when that waits for a signature, or null
   * @param asked itself when it perhaps waits for a call to its Old Practice, or null
   * @param make with all four, which are read apart
   */
  private record Row(
      UUID entry,
      DirectoryEntry typed,
      UUID namedAs,
      UUID unsigned,
      Place place,
      Meanwhile.Asked asked,
      Make make) {}

  /** What is read apart, for many at once. */
  @FunctionalInterface
  private interface Make {
    ListedRequest of(
        DirectoryEntry oldPractice, DirectoryEntry namedAs, FormNews form, Meanwhile meanwhile);
  }

  private static List<Row> rows(
      PreparedStatement question, Viewer viewer, LocalDate day, boolean isOpen)
      throws SQLException {
    var now = viewer.now();
    var zone = viewer.zone();
    // Without any stop. What was sent later certainly hasn't waited long enough.
    var waited = Weekdays.before(now, zone, viewer.weekdaysUntilCall());
    var today = viewer.today();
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
        var lockedAt = momentOf(answer.getObject(12, OffsetDateTime.class));
        var isOnHold = answer.getBoolean(13);
        var hasNotes = answer.getBoolean(14);
        var addressNews = Known.of(AddressNews.class, answer.getString(15));
        var isToSendAgain =
            addressNews != null && addressNews.isAddressRight() && answer.getBoolean(16);
        var isTwice = answer.getBoolean(18);
        var pausedUntil = answer.getObject(19, LocalDate.class);
        var askedOn = answer.getObject(20, LocalDate.class);
        var link = moments(answer.getArray(21));
        var linkEnd = link.isEmpty() ? null : link.getFirst();
        var createdAt = answer.getObject(9, OffsetDateTime.class).toInstant();
        var pack = answer.getObject(22, UUID.class);
        var isUrgent = answer.getBoolean(23);
        var ranOutAt = momentOf(answer.getObject(24, OffsetDateTime.class));
        var isFormReturned = answer.getBoolean(25);
        var mark = answer.getObject(26, UUID.class);
        var heldSince = momentOf(answer.getObject(27, OffsetDateTime.class));
        var sentMark = answer.getObject(28, UUID.class);
        var waitsForOthers = answer.getBoolean(29);
        var calls = PatientCalls.read(answer.getArray(30));
        var hasRecord = answer.getBoolean(31);
        var aboutAnother = reasons(answer.getArray(32));
        var oldPracticeLater = putOff(answer, 33);
        var patientLater = putOff(answer, 35);
        var sendBy = momentOf(answer.getObject(37, OffsetDateTime.class));
        var isToBeDecided = answer.getBoolean(38);
        var blocked = answer.getLong(39);
        var newestRound = answer.getInt(43);
        var addedAt = momentOf(answer.getObject(44, OffsetDateTime.class));
        var isSent = status == Status.SENT && !isAboutToLeave;
        var perhapsCalls =
            isSent && !since.isAfter(waited)
                || TaskReasons.isLost(email)
                || addressNews == AddressNews.STOPPED
                || ranOutAt != null;
        var linkEndsOn = linkEnd == null ? null : LocalDate.ofInstant(linkEnd, zone);
        var isLinkOver = linkEnd != null && !linkEnd.isAfter(now);
        var isComing = isOpen && appointment != null && !appointment.isBefore(day);
        rows.add(
            new Row(
                answer.getObject(4, UUID.class),
                PackRows.typed(answer, 40),
                answer.getObject(17, UUID.class),
                status == Status.WAITING_FOR_SIGNATURE ? pack : null,
                new Place(day, isComing ? appointment : null, isOpen ? createdAt : since, id),
                perhapsCalls ? new Meanwhile.Asked(id, sentMark, since) : null,
                (oldPractice, namedAs, form, meanwhile) -> {
                  var paused = whileAhead(pausedUntil, oldPractice, now);
                  var facts =
                      new TaskReasons.Facts(
                          status,
                          since,
                          isAboutToLeave,
                          lockedAt,
                          addressNews,
                          mark,
                          heldSince,
                          email,
                          ranOutAt,
                          paused != null,
                          askedOn,
                          meanwhile,
                          linkEndsOn,
                          isLinkOver,
                          !link.isEmpty()
                              && LinkEnds.of(
                                      viewer.links(),
                                      link.get(1),
                                      link.get(2),
                                      link.get(0),
                                      zone,
                                      oldPractice.state())
                                  .canBeExtended(viewer.links().extension()),
                          isToBeDecided,
                          sendBy != null && !sendBy.isAfter(now),
                          waitsForOthers,
                          isFormReturned,
                          form,
                          aboutAnother,
                          hasRecord,
                          blocked,
                          calls);
                  return new ListedRequest(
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
                      createdAt,
                      appointment,
                      isUrgent,
                      isAboutToLeave,
                      email,
                      lockedAt != null,
                      isOnHold,
                      hasNotes,
                      addressNews,
                      isToSendAgain,
                      isTwice,
                      paused,
                      askedOn,
                      linkEndsOn,
                      isLinkOver,
                      newestRound,
                      addedAt,
                      Needs.of(
                          TaskReasons.of(facts, viewer.allowed()),
                          oldPracticeLater,
                          patientLater,
                          today));
                }));
      }
    }
    return rows;
  }

  private static Set<RefusedWhy> reasons(Array stored) throws SQLException {
    return stored == null
        ? Set.of()
        : Stream.of((String[]) stored.getArray())
            .map(why -> Known.of(RefusedWhy.class, why))
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
  }

  /**
   * @param place of the day, and the keys come after it
   */
  private static Needs.PutOff putOff(ResultSet answer, int place) throws SQLException {
    var until = answer.getObject(place, LocalDate.class);
    return until == null
        ? null
        : new Needs.PutOff(until, Set.of((String[]) answer.getArray(place + 1).getArray()));
  }

  private static List<Instant> moments(Array stored) throws SQLException {
    return stored == null
        ? List.of()
        : Stream.of((Timestamp[]) stored.getArray()).map(Timestamp::toInstant).toList();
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
  private static RequestPage page(Connection connection, Viewer viewer, List<Row> rows, int most)
      throws SQLException {
    var shown = rows.subList(0, Math.min(rows.size(), most));
    return new RequestPage(
        shown(connection, viewer, shown),
        rows.size() > most ? shown.getLast().place() : null,
        List.of(),
        null,
        null);
  }

  private static List<ListedRequest> shown(Connection connection, Viewer viewer, List<Row> rows)
      throws SQLException {
    var entries =
        Directory.entries(
            connection,
            rows.stream()
                .flatMap(row -> Stream.of(row.entry(), row.namedAs()))
                .filter(Objects::nonNull)
                .collect(Collectors.toSet()));
    var forms =
        FormEmailRows.news(
            connection,
            rows.stream().map(Row::unsigned).filter(Objects::nonNull).collect(Collectors.toSet()),
            viewer.now());
    var meanwhile =
        Meanwhile.of(
            connection, rows.stream().map(Row::asked).filter(Objects::nonNull).toList(), viewer);
    return rows.stream()
        .map(row ->
            row.make()
                .of(
                    row.entry() == null ? row.typed() : entries.get(row.entry()),
                    entries.get(row.namedAs()),
                    row.unsigned() == null
                        ? FormNews.NONE
                        : forms.getOrDefault(row.unsigned(), FormNews.NONE),
                    meanwhile.getOrDefault(row.place().id(), Meanwhile.NOTHING)))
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

  /**
   * SQL: whether the Request "r" is Complete because its Record arrived another way. Somebody can
   * have asked for more files since and confirmed those, and then it isn't so any more.
   */
  static final String IS_ARRIVED =
      "coalesce(r.status = 'COMPLETE' AND r.arrived_at = r.status_since, false)";

  /** As {@link #IS_ARRIVED}. */
  static boolean isArrived(Connection connection, UUID request) throws SQLException {
    return arrival(connection, request).isPresent();
  }

  /**
   * How it arrived, and when that was recorded, while {@link #IS_ARRIVED}.
   *
   * @param route null when only a later release knows it
   */
  record Arrival(Route route, Instant at) {}

  static Optional<Arrival> arrival(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT r.arrived_by, r.arrived_at FROM transfers.request r WHERE r.id = ? AND "
                + IS_ARRIVED)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Arrival(
                    Known.of(Route.class, answer.getString(1)),
                    answer.getObject(2, OffsetDateTime.class).toInstant()))
            : Optional.empty();
      }
    }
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
