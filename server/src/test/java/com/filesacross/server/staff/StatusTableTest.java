package com.filesacross.server.staff;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.history.Actor;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import com.filesacross.transfers.requests.StatusRefusedException;
import com.filesacross.transfers.requests.StatusTable;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.postgresql.util.PSQLException;

/**
 * EVERY_STATUS (Q-16): the status table of the product requirements, written by hand once more. The
 * code and the database must both say exactly the same.
 */
@ServerTest
class StatusTableTest {

  /** From, then what can come next. In brackets why it is closed, or why it was. */
  private static final String TABLE =
      """
      -: WAITING_FOR_SIGNATURE NEW_FROM_WEBSITE
      WAITING_FOR_SIGNATURE: READY_TO_SEND COMPLETE CLOSED(NOT_SIGNED,WITHDRAWN,CLOSED_BY_STAFF)
      NEW_FROM_WEBSITE: READY_TO_SEND COMPLETE CLOSED(NOT_OUR_PATIENT,WITHDRAWN,CLOSED_BY_STAFF)
      READY_TO_SEND: SENT COMPLETE CLOSED(NOT_SENT_IN_TIME,WITHDRAWN,CLOSED_BY_STAFF)
      SENT: OPENED SENT COMPLETE CLOSED(EXPIRED,WITHDRAWN,CLOSED_BY_STAFF)
      OPENED: BEING_CHECKED CANNOT_UPLOAD REFUSED SENT COMPLETE CLOSED(EXPIRED,WITHDRAWN,CLOSED_BY_STAFF)
      CANNOT_UPLOAD: BEING_CHECKED OPENED SENT COMPLETE CLOSED(EXPIRED,WITHDRAWN,CLOSED_BY_STAFF)
      REFUSED: SENT COMPLETE CLOSED(WITHDRAWN,CLOSED_BY_STAFF)
      BEING_CHECKED: RECEIVED OPENED SENT COMPLETE CLOSED(WITHDRAWN,CLOSED_BY_STAFF)
      RECEIVED: RECEIVED COMPLETE SENT NOT_COLLECTED
      NOT_COLLECTED: SENT CLOSED(CLOSED_BY_STAFF)
      COMPLETE: SENT
      CLOSED: WAITING_FOR_SIGNATURE(CLOSED_BY_STAFF) NEW_FROM_WEBSITE(CLOSED_BY_STAFF) READY_TO_SEND(EXPIRED,CLOSED_BY_STAFF)\
      """;

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;

  private Practice practice;

  @BeforeEach
  void onePractice() {
    helper.startEmpty();
    practice = practices.add().one();
    // No Old Practice sent anything yet.
    helper.asAdministrator("DELETE FROM transfers.delivery");
    practices.confirmAddress(practice, practice.directoryEntry());
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  /** Each as "FROM TO REASON", with "-" for none. */
  private static List<String> expected() {
    var all = new ArrayList<String>();
    for (var line : TABLE.lines().toList()) {
      var parts = line.split(": ");
      for (var next : parts[1].split(" ")) {
        var to = next.replaceAll("\\(.*", "");
        var reasons = next.contains("(") ? next.replaceAll(".*\\(|\\)", "") : "-";
        for (var reason : reasons.split(",")) {
          all.add(String.join(" ", parts[0], to, reason));
        }
      }
    }
    return all;
  }

  private static <T> List<T> orNone(T[] values) {
    return Stream.concat(Stream.of((T) null), Arrays.stream(values)).toList();
  }

  private static String text(Object value) {
    return value == null ? "-" : value.toString();
  }

  @Test
  void theCodeHasExactlyThisTable() {
    var allowed = new ArrayList<String>();
    for (var from : orNone(Status.values())) {
      for (var to : Status.values()) {
        for (var reason : orNone(ClosedReason.values())) {
          if (StatusTable.allows(from, to, reason)) {
            allowed.add(String.join(" ", text(from), text(to), text(reason)));
          }
        }
      }
    }
    assertThat(allowed).containsExactlyInAnyOrderElementsOf(expected());
  }

  @Test
  void theDatabaseHasExactlyThisTable() {
    assertThat(
            helper.asAdministrator(
                """
                SELECT concat_ws(' ', coalesce(a, '-'), b, coalesce(r, '-'))
                FROM unnest(ARRAY[NULL, %s]) a, unnest(ARRAY[%s]) b, unnest(ARRAY[NULL, %s]) r
                WHERE transfers.allows_status(a, b, r)\
                """
                    .formatted(
                        quoted(Status.values()),
                        quoted(Status.values()),
                        quoted(ClosedReason.values()))))
        .containsExactlyInAnyOrderElementsOf(expected());
  }

  private static String quoted(Enum<?>[] values) {
    return String.join(", ", Arrays.stream(values).map(value -> "'" + value.name() + "'").toList());
  }

  /** Really written, through the lifecycle and past it, from this status to each other one. */
  @ParameterizedTest
  @EnumSource(Status.class)
  void onlyAChangeOfTheTableIsWritten(Status from) {
    var reasonsBefore =
        from == Status.CLOSED ? List.of(ClosedReason.values()) : orNone(new ClosedReason[0]);
    for (var before : reasonsBefore) {
      for (var to : Status.values()) {
        for (var reason : orNone(ClosedReason.values())) {
          var isAllowed =
              (reason != null) == (to == Status.CLOSED)
                  && expected()
                      .contains(
                          String.join(
                              " ", text(from), text(to), text(reason == null ? before : reason)));
          var what = "%s (%s) to %s (%s)".formatted(from, before, to, reason);

          startAt(from, before, to);
          assertThat(changesInTheLifecycle(to, reason)).as(what).isEqualTo(isAllowed);
          assertThat(stored()).as(what).isEqualTo(isAllowed ? now(to, reason) : now(from, before));
          startAt(from, before, to);
          assertThat(changesInTheDatabase(to, reason)).as(what).isEqualTo(isAllowed);
        }
      }
    }
  }

  private static String now(Status status, ClosedReason reason) {
    return status + " " + text(reason);
  }

  private String stored() {
    return helper
        .asAdministrator(
            "SELECT status || ' ' || coalesce(closed_reason, '-') FROM transfers.request WHERE id = '%s'"
                .formatted(practice.request()))
        .getFirst();
  }

  /** Any status, without the way there. Signed, unless it is about to wait for the signature. */
  private void startAt(Status status, ClosedReason reason, Status next) {
    // All at once, so that the trigger is never left off for the tests after this one.
    helper.asAdministrator(
        """
        ALTER TABLE transfers.signing_pack DISABLE TRIGGER keep_signed;
        UPDATE transfers.signing_pack SET (signed_at, frozen_at) = (%1$s, %1$s);
        ALTER TABLE transfers.signing_pack ENABLE TRIGGER keep_signed\
        """
            .formatted(next == Status.WAITING_FOR_SIGNATURE ? "NULL" : "now()"));
    // Only a closed one has a day on which it is deleted. The form names it, until a row needs that
    // it doesn't.
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET delete_at = NULL;
        INSERT INTO transfers.signed_recipient (pack_id, entry_id, practice_id)
          SELECT pack_id, entry_id, practice_id FROM transfers.request WHERE id = '%s'
          ON CONFLICT DO NOTHING\
        """
            .formatted(practice.request()));
    helper.asAdministrator("ALTER TABLE transfers.request DISABLE TRIGGER check_status");
    try {
      write(status, reason);
    } finally {
      helper.asAdministrator("ALTER TABLE transfers.request ENABLE TRIGGER check_status");
    }
    if (status == Status.CLOSED
        && (next == Status.READY_TO_SEND || next == Status.NEW_FROM_WEBSITE)) {
      wasSignedBefore(next == Status.READY_TO_SEND);
    }
  }

  /**
   * A closed one goes back to where it was, and only the signature and the name on the form say
   * that. Which of the steps it is, {@link ReopenRequestTest} shows.
   */
  private void wasSignedBefore(boolean isNamed) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET only_waited = false WHERE id = '%1$s';
        DELETE FROM transfers.signed_recipient;
        INSERT INTO transfers.signed_recipient (pack_id, entry_id, practice_id)
          SELECT pack_id, entry_id, practice_id FROM transfers.request WHERE id = '%1$s' AND %2$s\
        """
            .formatted(practice.request(), isNamed));
  }

  private void write(Status status, ClosedReason reason) {
    helper.asAdministrator(
        "UPDATE transfers.request SET status = '%s', closed_reason = %s, sent_to = 'a@old.example', sent_mark = gen_random_uuid() WHERE id = '%s'"
            .formatted(status, reason == null ? "NULL" : "'" + reason + "'", practice.request()));
  }

  private boolean changesInTheLifecycle(Status to, ClosedReason reason) {
    try {
      transactions.run(
          PracticeScope.of(practice.id()),
          connection -> {
            lifecycle.change(
                connection, Actor.person(practice.practiceAdmin()), practice.request(), to, reason);
            return null;
          });
      return true;
    } catch (StatusRefusedException e) {
      return false;
    }
  }

  private boolean changesInTheDatabase(Status to, ClosedReason reason) {
    try {
      write(to, reason);
      return true;
    } catch (IllegalStateException e) {
      assertThat(e.getCause())
          .isInstanceOfSatisfying(
              SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("23514"));
      return false;
    }
  }

  @ParameterizedTest
  @EnumSource(Status.class)
  void aNewRequestBeginsOnlyWhereTheTableSays(Status first) {
    var isAllowed = expected().contains("- " + first + " -");
    var statement =
        """
        INSERT INTO transfers.request (id, practice_id, pack_id, entry_id, reference, status,
          status_since, closed_reason, created_at)
        SELECT gen_random_uuid(), practice_id, pack_id, '%s', '222-222', '%s', now(), %s, now()
        FROM transfers.request WHERE id = '%s'\
        """
            .formatted(
                helper
                    .asAdministrator(
                        "SELECT id FROM transfers.directory_entry WHERE id <> '%s'"
                            .formatted(practice.directoryEntry()))
                    .getFirst(),
                first,
                first == Status.CLOSED ? "'WITHDRAWN'" : "NULL",
                practice.request());
    if (isAllowed) {
      helper.asAdministrator(statement);
    } else {
      assertThatThrownBy(() -> helper.asAdministrator(statement))
          .cause()
          .isInstanceOfSatisfying(
              PSQLException.class,
              error ->
                  assertThat(error.getServerErrorMessage().getConstraint())
                      .isEqualTo("request_status_table"));
    }
  }

  /** The old and the new status, when it changed, by whom, and why. */
  @Test
  void eachChangeIsRecorded() {
    helper.asAdministrator("TRUNCATE core.history");
    clock.forward(Duration.ofMinutes(5));
    assertThat(changesInTheLifecycle(Status.SENT, null)).isFalse();
    assertThat(helper.history()).isEmpty();
    assertThat(changesInTheLifecycle(Status.CLOSED, ClosedReason.WITHDRAWN)).isTrue();
    assertThat(
            helper.asAdministrator(
                """
                SELECT concat_ws(' ', type, actor_id, subject_id, details -> 'STATUS' ->> 'OLD',
                  details -> 'STATUS' ->> 'NEW', details ->> 'REASON') FROM core.history ORDER BY type\
                """))
        .containsExactly(
            "REQUEST_STATUS_CHANGED %s %s WAITING_FOR_SIGNATURE CLOSED WITHDRAWN"
                .formatted(practice.practiceAdmin(), practice.request()),
            // It was the last one that waited, so the form on the tablet ended too.
            "SIGNING_ENDED %s %s NOT_POSSIBLE"
                .formatted(practice.practiceAdmin(), practice.signingPack()));
    assertThat(
            helper.asAdministrator(
                """
                SELECT status_since - created_at FROM transfers.request WHERE id = '%s'\
                """
                    .formatted(practice.request())))
        .containsExactly("00:05:00");
  }

  /** Only what is signed is sent, and only what isn't signed can wait for the signature again. */
  @ParameterizedTest
  @CsvSource({
    "CLOSED, WAITING_FOR_SIGNATURE, false",
    "CLOSED, READY_TO_SEND, true",
    "COMPLETE, SENT, true"
  })
  void whatComesNextAlsoDependsOnTheSignature(Status from, Status to, boolean whenSigned) {
    var reason = from == Status.CLOSED ? ClosedReason.CLOSED_BY_STAFF : null;
    // With the signature that this change needs, and then without it.
    startAt(from, reason, to);
    assertThat(changesInTheLifecycle(to, null)).isTrue();
    startAt(from, reason, whenSigned ? Status.WAITING_FOR_SIGNATURE : Status.SENT);
    assertThat(changesInTheLifecycle(to, null)).isFalse();
    assertThat(stored()).isEqualTo(now(from, reason));
  }

  /**
   * From when a reminder is counted (Story 5.1), written by hand once more: from now, from before,
   * or from nothing, because none can come. "It ran out" stays only when nothing begins again.
   */
  @ParameterizedTest
  @CsvSource({
    "READY_TO_SEND, SENT, NOW, false",
    "SENT, SENT, NOW, false",
    "SENT, OPENED, BEFORE, true",
    "OPENED, SENT, NOW, false",
    "CANNOT_UPLOAD, OPENED, NOW, false",
    "BEING_CHECKED, OPENED, NOW, false",
    "REFUSED, SENT, NOW, false",
    "COMPLETE, SENT, NOW, false",
    "OPENED, CANNOT_UPLOAD, NOTHING, true",
    "OPENED, REFUSED, NOTHING, true",
    "OPENED, BEING_CHECKED, NOTHING, true",
    "SENT, COMPLETE, NOTHING, true"
  })
  void whenRemindersAreCountedAnew(Status from, Status to, String since, boolean staysRunOut) {
    startAt(from, null, to);
    var before = clock.instant().minus(Duration.ofDays(3));
    helper.asAdministrator(
        "UPDATE transfers.request SET remind_from = '%1$s', reminders_ran_out_at = '%1$s' WHERE id = '%2$s'"
            .formatted(before, practice.request()));
    assertThat(changesInTheLifecycle(to, null)).isTrue();
    assertThat(
            helper.asAdministrator(
                """
                SELECT CASE remind_from WHEN '%s' THEN 'NOW' WHEN '%s' THEN 'BEFORE' ELSE
                  coalesce(remind_from::text, 'NOTHING') END || ' ' || (reminders_ran_out_at IS NOT NULL)
                FROM transfers.request WHERE id = '%s'\
                """
                    .formatted(clock.instant(), before, practice.request())))
        .containsExactly(since + " " + staysRunOut);
  }

  /** Files were added, and it has been there since the first time. Each sending begins again. */
  @ParameterizedTest
  @EnumSource(
      value = Status.class,
      names = {"SENT", "RECEIVED"})
  void whatStaysHasBeenThereSinceTheFirstTime(Status status) {
    startAt(status, null, status);
    var since = "SELECT status_since FROM transfers.request WHERE id = '%s'";
    var before = helper.asAdministrator(since.formatted(practice.request()));
    clock.forward(Duration.ofMinutes(5));
    assertThat(changesInTheLifecycle(status, null)).isTrue();
    var stays = helper.asAdministrator(since.formatted(practice.request())).equals(before);
    assertThat(stays).isEqualTo(status != Status.SENT);
    assertThat(changesInTheLifecycle(status == Status.SENT ? Status.OPENED : Status.SENT, null))
        .isTrue();
    assertThat(helper.asAdministrator(since.formatted(practice.request()))).isNotEqualTo(before);
  }
}
