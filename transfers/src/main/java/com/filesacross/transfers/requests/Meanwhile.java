package com.filesacross.transfers.requests;

import com.filesacross.core.email.EmailState;
import com.filesacross.transfers.directory.Calls;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * What happened to a Request since it was sent, as far as it makes a call to its Old Practice
 * another one (FR-21). Somebody who put a call off must hear of it again when its reason went and
 * came back, and the status alone doesn't show that.
 *
 * <p>It is asked only about those that perhaps wait for such a call, and for all of them at once.
 *
 * @param stopped for how long nobody could open it, because the practice was suspended or the
 *     address was held up
 * @param hasWaited whether it was sent long enough ago without that, in full weekdays
 * @param dayChosenAt when somebody paused its reminders or chose the day of one the last time, or
 *     null
 * @param unlockedAt when its link was unlocked the last time, or null
 * @param reminder the newest one that left with its link, or null
 * @param lostReminder the newest of those that can't have arrived, or null
 * @param callEndedAt when a call about its stopped address was decided the last time, or null
 */
record Meanwhile(
    Duration stopped,
    boolean hasWaited,
    Instant dayChosenAt,
    Instant unlockedAt,
    UUID reminder,
    UUID lostReminder,
    Instant callEndedAt) {

  /** Of one that waits for no such call. */
  static final Meanwhile NOTHING =
      new Meanwhile(Duration.ZERO, false, null, null, null, null, null);

  /**
   * One that perhaps waits for such a call.
   *
   * @param mark of the address that it went to, or null
   * @param since when it got its status
   */
  record Asked(UUID request, UUID mark, Instant since) {}

  /** From when until when nothing went on. */
  private record Span(Instant from, Instant to) {}

  /** IDs are made in the order of time, so the greatest one is that of the newest reminder. */
  private static final String PAST =
      """
      SELECT r.id,
        (SELECT max(h.happened_at) FROM core.history h
          WHERE h.subject_id = r.id AND h.type IN ('REMINDERS_PAUSED', 'REMINDER_CHOSEN')),
        g.unlocked_at, n.newest, n.lost, %s
      FROM transfers.request r
        LEFT JOIN LATERAL (SELECT a.id, a.unlocked_at FROM core.access_grant a
          WHERE a.subject_id = r.id AND a.purpose = 'UPLOAD'
          ORDER BY a.made_at DESC, a.id DESC LIMIT 1) g ON true
        LEFT JOIN LATERAL (
          SELECT max(one.id) AS newest,
            max(one.id) FILTER (WHERE one.state NOT IN ('SENT', 'DELIVERED', 'DELAYED')) AS lost
          FROM (SELECT e.id::text AS id, %s AS state FROM transfers.request_reminder m
            JOIN core.email e
              ON e.about_id = m.id AND e.template = 'REQUEST_REMINDER' AND e.state = 'SENT'
            WHERE m.grant_id = g.id) one
          WHERE one.state <> 'NOT_TRIED') n ON true
      WHERE r.id = ANY (?)\
      """
          .formatted(Calls.lastEndedAgain("r.entry_id"), EmailState.SQL);

  /**
   * @param asked each Request once
   * @return of every one that is there
   */
  static Map<UUID, Meanwhile> of(Connection connection, Collection<Asked> asked, Viewer viewer)
      throws SQLException {
    if (asked.isEmpty()) {
      return Map.of();
    }
    var suspended = suspended(connection, viewer.now());
    var held = held(connection, asked, viewer.now());
    var byRequest = new HashMap<UUID, Asked>();
    asked.forEach(one -> byRequest.put(one.request(), one));
    try (var question = connection.prepareStatement(PAST)) {
      question.setArray(1, connection.createArrayOf("uuid", byRequest.keySet().toArray()));
      try (var answer = question.executeQuery()) {
        var found = new HashMap<UUID, Meanwhile>();
        while (answer.next()) {
          var id = answer.getObject(1, UUID.class);
          var one = byRequest.get(id);
          var spans = new ArrayList<>(suspended);
          spans.addAll(held.getOrDefault(one.mark(), List.of()));
          var stops = together(spans, one.since(), viewer.now());
          found.put(
              id,
              new Meanwhile(
                  stops.stream()
                      .map(span -> Duration.between(span.from(), span.to()))
                      .reduce(Duration.ZERO, Duration::plus),
                  hasWaited(one.since(), stops, viewer),
                  moment(answer.getObject(2, OffsetDateTime.class)),
                  moment(answer.getObject(3, OffsetDateTime.class)),
                  id(answer.getString(4)),
                  id(answer.getString(5)),
                  moment(answer.getObject(6, OffsetDateTime.class))));
        }
        return found;
      }
    }
  }

  /** What was stopped on a weekend took no weekday away. */
  private static boolean hasWaited(Instant since, List<Span> stops, Viewer viewer) {
    var zone = viewer.zone();
    var lost =
        stops.stream()
            .map(span -> Weekdays.between(span.from(), span.to(), zone))
            .reduce(Duration.ZERO, Duration::plus);
    return !since.isAfter(
        Weekdays.before(Weekdays.back(viewer.now(), lost, zone), zone, viewer.weekdaysUntilCall()));
  }

  /** In order, and no moment twice. */
  private static List<Span> together(List<Span> spans, Instant from, Instant to) {
    var found = new ArrayList<Span>();
    for (var one : spans.stream().sorted(Comparator.comparing(Span::from)).toList()) {
      var begins = latest(one.from(), found.isEmpty() ? from : found.getLast().to());
      var ends = one.to().isBefore(to) ? one.to() : to;
      if (begins.isBefore(ends)) {
        found.add(new Span(begins, ends));
      }
    }
    return found;
  }

  private static Instant latest(Instant one, Instant other) {
    return one.isAfter(other) ? one : other;
  }

  /** The same for every Request of the practice. */
  private static List<Span> suspended(Connection connection, Instant now) throws SQLException {
    try (var question =
            connection.prepareStatement(
                "SELECT started_at, ended_at FROM core.practice_stop WHERE kind = 'SUSPENDED'");
        var answer = question.executeQuery()) {
      var found = new ArrayList<Span>();
      while (answer.next()) {
        var ended = moment(answer.getObject(2, OffsetDateTime.class));
        found.add(
            new Span(
                moment(answer.getObject(1, OffsetDateTime.class)), ended == null ? now : ended));
      }
      return found;
    }
  }

  private static Map<UUID, List<Span>> held(
      Connection connection, Collection<Asked> asked, Instant now) throws SQLException {
    var marks = asked.stream().map(Asked::mark).filter(Objects::nonNull).distinct().toArray();
    try (var question =
        connection.prepareStatement(
            """
            SELECT m.mark, h.found_began, h.found_ended
            FROM unnest(?) m (mark) CROSS JOIN LATERAL core.held_spans(m.mark, ?) h\
            """)) {
      question.setArray(1, connection.createArrayOf("uuid", marks));
      question.setObject(2, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        var found = new HashMap<UUID, List<Span>>();
        while (answer.next()) {
          found
              .computeIfAbsent(answer.getObject(1, UUID.class), _ -> new ArrayList<>())
              .add(
                  new Span(
                      moment(answer.getObject(2, OffsetDateTime.class)),
                      moment(answer.getObject(3, OffsetDateTime.class))));
        }
        return found;
      }
    }
  }

  private static Instant moment(OffsetDateTime stored) {
    return stored == null ? null : stored.toInstant();
  }

  private static UUID id(String stored) {
    return stored == null ? null : UUID.fromString(stored);
  }
}
