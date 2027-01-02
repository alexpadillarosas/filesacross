package com.filesacross.server.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.util.PSQLException;

/**
 * What the database itself says about a stopped practice: when a time ends, and who may stop it.
 */
@ServerTest
class PracticeStopTest {

  private static final String AS_WRITTEN = "practice_stopped_as_written";
  private static final String STAYS = "practice_stop_stays";
  private static final String ONLY_PLATFORM = "practice_stop_only_platform";

  @Inject Transactions transactions;
  @Inject SignInHelper helper;
  @Inject TwoPractices practices;

  private Both both;

  @BeforeEach
  void twoPractices() {
    helper.startEmpty();
    both = practices.add();
  }

  /**
   * AGAIN. In hours: something that began at 0 and ends at 100 without a suspension. A span without
   * an end is still open.
   */
  @ParameterizedTest
  @CsvSource(
      nullValues = "none",
      value = {
        "none, 50, 100",
        "10 20, 50, 110",
        "10 20 30 40, 50, 120",
        // Touching, overlapping, and one inside another count once.
        "10 20 20 30, 50, 120",
        "10 30 20 40, 50, 130",
        "10 40 20 30, 50, 130",
        // As long as it goes on.
        "90 -, 95, 105",
        "90 -, 300, 310",
        "10 20 90 -, 95, 115",
        // It began when the time was over already.
        "100 120, 200, 100",
        "105 120, 200, 100",
        "105 -, 200, 100",
        // Before the start, and across it.
        "-20 -5, 50, 100",
        "-20 5, 50, 105",
        "-20 -, 5, 105",
        // Across the end, and one that began in the time that the first one gave.
        "90 110, 200, 120",
        "90 110 112 120, 200, 128",
        // That time was over when the second or third one began.
        "90 95 110 120, 200, 105",
        "90 95 104 106 110 120, 200, 107",
        "90 95 105 200, 300, 105",
        // Not yet, for a clock that went back.
        "60 -, 50, 100",
        "60 70, 50, 100",
        // The end lies ahead, so only what has passed counts.
        "90 200, 95, 105",
        "10 20 90 200, 95, 115",
        "90 200, 300, 210"
      })
  void aTimeIsLongerByWhatWasSuspendedAndCountsItOnce(String spans, int now, int expected) {
    addSpans(both.one().id(), "SUSPENDED", spans);
    assertThat(endOf(PracticeScope.of(both.one().id()), now)).isEqualTo(hours(expected));
    // OTHERS, and whoever is in no practice.
    assertThat(endOf(PracticeScope.of(both.other().id()), now)).isEqualTo(hours(100));
    assertThat(endOf(PracticeScope.PLATFORM, now)).isEqualTo(hours(100));
    assertThat(endOf(PracticeScope.NONE, now)).isEqualTo(hours(100));
  }

  @Test
  void onlyASuspensionMakesATimeLonger() {
    addSpans(both.one().id(), "NO_NEW_REQUESTS", "10 20 30 -");
    assertThat(endOf(PracticeScope.of(both.one().id()), 50)).isEqualTo(hours(100));
  }

  /** Nothing without an end gets one. */
  @Test
  void noEndStaysNoEnd() {
    addSpans(both.one().id(), "SUSPENDED", "10 20");
    assertThat(
            one(
                PracticeScope.of(both.one().id()),
                "SELECT core.end_with_stops(now(), NULL, now()) IS NULL"))
        .isEqualTo("t");
  }

  /** A day in which the clocks change isn't 24 hours long. */
  @Test
  void theTimeIsExactAlsoWhenTheClocksChange() {
    helper.asAdministrator(
        """
        INSERT INTO core.practice_stop (id, practice_id, kind, reason, started_at, started_by, ended_at,
          ended_by)
        VALUES (gen_random_uuid(), '%s', 'SUSPENDED', 'Invented', '2027-04-01T00:00:00.000001Z',
          gen_random_uuid(), '2027-04-08T00:00:00Z', gen_random_uuid())\
        """
            .formatted(both.one().id()));
    assertThat(
            one(
                PracticeScope.of(both.one().id()),
                """
                SELECT core.end_with_stops('2027-03-30Z', '2027-04-02Z', '2027-05-01Z')
                  = '2027-04-08T23:59:59.999999Z'
                FROM set_config('TimeZone', 'Australia/Sydney', true)\
                """))
        .isEqualTo("t");
  }

  // Who may stop it

  @Test
  void theStoredValuesChangeOnlyTogetherWithTheRows() {
    var own = PracticeScope.of(both.one().id());
    for (var statement :
        List.of(
            "UPDATE core.practice SET status = 'SUSPENDED'",
            "UPDATE core.practice_product SET switched_on = false")) {
      assertRefusedBy(AS_WRITTEN, own, statement);
    }
    run(own, insert("SUSPENDED"), "UPDATE core.practice SET status = 'SUSPENDED'");
    run(own, insert("NO_NEW_REQUESTS"), "UPDATE core.practice_product SET switched_on = false");
    // Any fault in the practice that tries to lift one. BOTH: one says nothing about the other.
    assertRefusedBy(AS_WRITTEN, own, "UPDATE core.practice SET status = 'ACTIVE'");
    assertRefusedBy(AS_WRITTEN, own, "UPDATE core.practice_product SET switched_on = true");
    run(own, close("SUSPENDED"), "UPDATE core.practice SET status = 'ACTIVE'");
    assertRefusedBy(AS_WRITTEN, own, "UPDATE core.practice_product SET switched_on = true");
    run(own, close("NO_NEW_REQUESTS"), "UPDATE core.practice_product SET switched_on = true");
  }

  /**
   * Whoever helps can change the practice, but sees no stop, and "none" must not look like over.
   */
  @Test
  void helpingNeverLiftsASuspension() {
    var own = PracticeScope.of(both.one().id());
    run(own, insert("SUSPENDED"), "UPDATE core.practice SET status = 'SUSPENDED'");
    var helping = PracticeScope.helping(both.one().id());
    assertRefusedBy(AS_WRITTEN, helping, "UPDATE core.practice SET status = 'ACTIVE'");
    assertRefusedBy(AS_WRITTEN, helping, "UPDATE core.practice SET status = 'SUSPENDED'");
    assertThat(one(helping, "SELECT count(*) FROM core.practice_stop")).isEqualTo("0");
    run(helping, close("SUSPENDED"));
    assertThat(state()).containsExactly("SUSPENDED true true", "ACTIVE true false");
    // Its products aren't visible to change at all.
    run(helping, "UPDATE core.practice_product SET switched_on = false");
    assertThat(state()).containsExactly("SUSPENDED true true", "ACTIVE true false");
  }

  /** Neither the platform nor another practice even sees the row. */
  @Test
  void nobodyElseReachesIt() {
    run(
        PracticeScope.of(both.one().id()),
        insert("SUSPENDED"),
        "UPDATE core.practice SET status = 'SUSPENDED'");
    var ofOne = " WHERE %s = '" + both.one().id() + "'";
    for (var scope :
        List.of(PracticeScope.PLATFORM, PracticeScope.NONE, PracticeScope.of(both.other().id()))) {
      run(
          scope,
          "UPDATE core.practice SET status = 'ACTIVE'" + ofOne.formatted("id"),
          close("SUSPENDED") + " AND practice_id = '" + both.one().id() + "'",
          "UPDATE core.practice_product SET switched_on = false" + ofOne.formatted("practice_id"));
    }
    assertThat(state()).containsExactly("SUSPENDED true true", "ACTIVE true false");
  }

  @Test
  void whatIsClosedStaysAndNothingStartsClosed() {
    var own = PracticeScope.of(both.one().id());
    run(own, insert("SUSPENDED"), "UPDATE core.practice SET status = 'SUSPENDED'");
    run(own, close("SUSPENDED"), "UPDATE core.practice SET status = 'ACTIVE'");
    for (var change :
        List.of(
            "ended_at = NULL, ended_by = NULL",
            "ended_at = now() + interval '1 day'",
            "reminded_at = now()")) {
      assertRefusedBy(
          STAYS, own, "UPDATE core.practice_stop SET " + change + " WHERE kind = 'SUSPENDED'");
    }
    // It would make every time longer.
    assertRefusedBy(
        ONLY_PLATFORM,
        own,
        """
        INSERT INTO core.practice_stop (id, kind, reason, started_at, started_by, ended_at, ended_by)
        VALUES (gen_random_uuid(), 'SUSPENDED', 'Invented', now(), gen_random_uuid(),
          now() + interval '9 days', gen_random_uuid())\
        """);
  }

  /** It would make every time longer too. Only clocks that differ a little are allowed for. */
  @Test
  void nothingBeginsLongAgo() {
    var own = PracticeScope.of(both.one().id());
    for (var kind : List.of("SUSPENDED", "NO_NEW_REQUESTS")) {
      var before = insert(kind).replace("now()", "now() - interval '%s'");
      assertRefusedBy(ONLY_PLATFORM, own, before.formatted("301 seconds"));
      run(own, before.formatted("299 seconds"));
    }
  }

  /**
   * V28 stops where a practice was suspended or switched off by hand, because nothing says since
   * when. The owner runs it, who sees the practices only without FORCE.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE core.practice SET status = 'SUSPENDED'",
        "UPDATE core.practice_product SET switched_on = false"
      })
  void theUpdateStopsWhereNothingSaysSinceWhen(String before) throws Exception {
    String migration;
    try (var file = getClass().getResourceAsStream("/db/migration/V28__suspend_a_practice.sql")) {
      migration = new String(file.readAllBytes(), StandardCharsets.UTF_8);
    }
    var look = migration.substring(0, migration.indexOf("CREATE TABLE"));
    // Nothing is wrong here yet.
    runAsOwner(look);
    helper.asAdministrator(before + " WHERE '" + both.one().id() + "' IN (" + idOf(before) + ")");
    assertThatThrownBy(() -> runAsOwner(look))
        .isInstanceOf(PSQLException.class)
        .hasMessageContaining("suspended or switched off already");
  }

  private static String idOf(String statement) {
    return statement.contains("practice_product") ? "practice_id" : "id";
  }

  private void runAsOwner(String sql) throws SQLException {
    try (var connection = helper.ownerDatabase().getConnection();
        var statement = connection.createStatement()) {
      connection.setAutoCommit(false);
      try {
        statement.execute(sql);
      } finally {
        connection.rollback();
      }
    }
  }

  @Test
  void nobodyOfThePracticeIsWhoeverStopsItOrEndsThat() {
    var own = PracticeScope.of(both.one().id());
    var person = both.one().practiceAdmin().toString();
    assertRefusedBy(
        ONLY_PLATFORM,
        own,
        """
        INSERT INTO core.practice_stop (id, kind, reason, started_at, started_by)
        VALUES (gen_random_uuid(), 'SUSPENDED', 'Invented', now(), '%s')\
        """
            .formatted(person));
    run(own, insert("SUSPENDED"));
    assertRefusedBy(
        ONLY_PLATFORM,
        own,
        "UPDATE core.practice_stop SET ended_at = now(), ended_by = '%s' WHERE ended_at IS NULL"
            .formatted(person));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "'SUSPENDED', '', now()",
        "'SUSPENDED', ' a', now()",
        "'SUSPENDED', repeat('a', 501), now()",
        "'ANOTHER', 'a', now()"
      })
  void whatIsStoredIsChecked(String values) {
    assertThatThrownBy(() ->
            run(
                PracticeScope.of(both.one().id()),
                "INSERT INTO core.practice_stop (id, kind, reason, started_at, started_by) VALUES"
                    + " (gen_random_uuid(), %s, gen_random_uuid())".formatted(values)))
        .cause()
        .isInstanceOfSatisfying(
            PSQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("23514"));
  }

  /** The reason and who it was are only for the Super Admin. */
  @Test
  void onlyThePlatformGetsTheList() {
    addSpans(both.one().id(), "SUSPENDED", "10 -");
    var sql = "SELECT count(*) || ' ' || count(found_reason) FROM core.list_practice_stops()";
    // With the one that each practice of the tests has.
    assertThat(one(PracticeScope.PLATFORM, sql)).isEqualTo("3 3");
    for (var scope :
        List.of(
            PracticeScope.NONE,
            PracticeScope.of(both.one().id()),
            PracticeScope.helping(both.one().id()))) {
      assertThat(one(scope, sql)).isEqualTo("0 0");
    }
  }

  private static String insert(String kind) {
    return """
    INSERT INTO core.practice_stop (id, kind, reason, started_at, started_by)
    VALUES (gen_random_uuid(), '%s', 'Invented', now(), gen_random_uuid())\
    """
        .formatted(kind);
  }

  private static String close(String kind) {
    return "UPDATE core.practice_stop SET ended_at = now(), ended_by = gen_random_uuid()"
        + " WHERE ended_at IS NULL AND kind = '%s'".formatted(kind);
  }

  /** Of each practice: its status, its product, and whether a suspension is open. */
  private List<String> state() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', p.status, o.switched_on::text, EXISTS (SELECT FROM core.practice_stop s
          WHERE s.practice_id = p.id AND s.kind = 'SUSPENDED' AND s.ended_at IS NULL)::text)
        FROM core.practice p JOIN core.practice_product o ON o.practice_id = p.id
        ORDER BY p.id <> '%s'\
        """
            .formatted(both.one().id()));
  }

  /**
   * @param spans the start and the end of each, "-" for one that is open, or null
   */
  private void addSpans(UUID practice, String kind, String spans) {
    var parts = spans == null ? new String[0] : spans.split(" ");
    for (var index = 0; index < parts.length; index += 2) {
      var isOpen = parts[index + 1].equals("-");
      helper.asAdministrator(
          """
          INSERT INTO core.practice_stop (id, practice_id, kind, reason, started_at, started_by,
            ended_at, ended_by)
          VALUES (gen_random_uuid(), '%s', '%s', 'Invented', %s, gen_random_uuid(), %s, %s)\
          """
              .formatted(
                  practice,
                  kind,
                  at(Integer.parseInt(parts[index])),
                  isOpen ? "NULL" : at(Integer.parseInt(parts[index + 1])),
                  isOpen ? "NULL" : "gen_random_uuid()"));
    }
  }

  private static String at(int hours) {
    return "timestamptz '2027-01-10Z' + interval '%d hours'".formatted(hours);
  }

  private static String hours(int number) {
    return number + ".000000";
  }

  private String endOf(PracticeScope scope, int now) {
    return one(
        scope,
        "SELECT round(extract(epoch FROM core.end_with_stops(%s, %s, %s) - %s) / 3600, 6)"
            .formatted(at(0), at(100), at(now), at(0)));
  }

  private String one(PracticeScope scope, String sql) {
    return transactions.run(
        scope,
        connection -> {
          try (var statement = connection.createStatement();
              var answer = statement.executeQuery(sql)) {
            answer.next();
            return answer.getString(1);
          }
        });
  }

  private void run(PracticeScope scope, String... statements) {
    transactions.run(
        scope,
        connection -> {
          try (var command = connection.createStatement()) {
            for (var statement : statements) {
              command.execute(statement);
            }
          }
          return null;
        });
  }

  private void assertRefusedBy(String rule, PracticeScope scope, String... statements) {
    assertThatThrownBy(() -> run(scope, statements))
        .cause()
        .isInstanceOfSatisfying(
            PSQLException.class,
            error -> assertThat(error.getServerErrorMessage().getConstraint()).isEqualTo(rule));
  }
}
