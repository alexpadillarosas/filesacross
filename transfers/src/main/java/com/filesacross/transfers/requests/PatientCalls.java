package com.filesacross.transfers.requests;

import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.ids.Ids;
import com.filesacross.transfers.requests.TaskReasons.Call;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Array;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Calls to a Patient, or to whoever signed, when no email can tell them (FR-24). Nothing can find
 * out whether somebody phoned, so such a call ends only when Staff say so. What they say about the
 * Patient is never stored here.
 *
 * <p>{@link #add} is the only way in, and only {@link PatientMessages} calls it, in the transaction
 * of what the Patient must hear.
 */
@ApplicationScoped
public class PatientCalls {

  /**
   * SQL: those of the Request "r" that nobody has made, the oldest first. Only the last one is said
   * on the phone. A problem that is there again is no second call while the first one waits, so it
   * comes last as long as it is there, whatever came between.
   */
  static final String OPEN_ONES =
      """
      ARRAY(SELECT c.id || ' ' || c.about FROM transfers.patient_call c
        WHERE c.request_id = r.id AND c.told_at IS NULL
        ORDER BY c.about = 'PROBLEM' AND (r.status = 'REFUSED'
          OR r.status = 'CLOSED' AND r.closed_reason <> 'WITHDRAWN'), c.made_at, c.id)\
      """;

  private final History history;
  private final Clock clock;

  public PatientCalls(History history, Clock clock) {
    this.history = history;
    this.clock = clock;
  }

  /**
   * @param stored as {@link #OPEN_ONES} gives them
   */
  static List<Call> read(Array stored) throws SQLException {
    var calls = new ArrayList<Call>();
    for (var one : (String[]) stored.getArray()) {
      var parts = one.split(" ", 2);
      calls.add(new Call(UUID.fromString(parts[0]), Known.of(PatientMessage.class, parts[1])));
    }
    return calls;
  }

  /** Somebody must phone. The same again while nobody has phoned stays one call. */
  public void add(Connection connection, UUID request, PatientMessage about) throws SQLException {
    var now = clock.instant();
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.patient_call (id, request_id, about, made_at) VALUES (?, ?, ?, ?)
            ON CONFLICT (request_id, about) WHERE told_at IS NULL DO NOTHING\
            """)) {
      change.setObject(1, Ids.next(now));
      change.setObject(2, request);
      change.setString(3, about.name());
      change.setObject(4, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /**
   * Somebody of the practice phoned. Whoever calls this holds the Request. Of one that somebody
   * ended before, the first time counts, and nothing is recorded again.
   *
   * @param calls those that the page showed
   * @return false when one of them isn't about this Request. Then nothing is changed
   */
  boolean done(Connection connection, UUID request, Collection<UUID> calls, UUID person)
      throws SQLException {
    var wanted = Set.copyOf(calls);
    if (!ofRequest(connection, request, wanted).equals(wanted)) {
      return false;
    }
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.patient_call SET told_at = ?, told_by = ?
            WHERE request_id = ? AND id = ANY (?) AND told_at IS NULL RETURNING about\
            """)) {
      change.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      change.setObject(2, person);
      change.setObject(3, request);
      change.setArray(4, connection.createArrayOf("uuid", wanted.toArray()));
      try (var answer = change.executeQuery()) {
        while (answer.next()) {
          var about = Known.of(PatientMessage.class, answer.getString(1));
          history.record(
              connection,
              HistoryEvent.PERSON_TOLD,
              Actor.person(person),
              request,
              about == null ? new Detail[0] : new Detail[] {Detail.of(Detail.Name.CHOICE, about)});
        }
      }
    }
    return true;
  }

  private static Set<UUID> ofRequest(Connection connection, UUID request, Set<UUID> wanted)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT id FROM transfers.patient_call WHERE request_id = ? AND id = ANY (?)")) {
      question.setObject(1, request);
      question.setArray(2, connection.createArrayOf("uuid", wanted.toArray()));
      try (var answer = question.executeQuery()) {
        var found = new HashSet<UUID>();
        while (answer.next()) {
          found.add(answer.getObject(1, UUID.class));
        }
        return found;
      }
    }
  }

  /** The Requests about which somebody must still phone, whatever became of them. */
  static List<UUID> requests(Connection connection) throws SQLException {
    try (var question =
            connection.prepareStatement(
                """
                SELECT DISTINCT request_id FROM transfers.patient_call WHERE told_at IS NULL\
                """);
        var answer = question.executeQuery()) {
      var found = new ArrayList<UUID>();
      while (answer.next()) {
        found.add(answer.getObject(1, UUID.class));
      }
      return found;
    }
  }
}
