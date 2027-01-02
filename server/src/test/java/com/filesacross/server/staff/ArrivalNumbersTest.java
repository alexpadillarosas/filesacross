package com.filesacross.server.staff;

import static com.filesacross.server.testing.SignInHelper.getIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.ArrivalNumbers;
import com.filesacross.transfers.requests.Route;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** How many Records of a practice arrived another way, for the Super Admin (Story 5.7, SM-1). */
@ServerTest
class ArrivalNumbersTest {

  @Inject SignInHelper helper;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject ArrivalNumbers numbers;

  private Both both;
  private String superAdmin;

  @BeforeEach
  void twoPractices() {
    helper.startEmpty();
    both = practices.add();
    superAdmin = helper.signedIn(helper.account());
  }

  private static String path(Object practice) {
    return "/api/staff/practices/%s/arrivals".formatted(practice);
  }

  private Response see(Object practice) {
    return getIn(superAdmin, path(practice));
  }

  /** Requests whose Record arrived like this, and that is all that counts here. */
  private void arrived(Practice practice, Route route, int count, String status) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id, arrived_by, arrived_at)
        SELECT gen_random_uuid(), pack_id, gen_random_uuid(),
          'X' || substr('QRTV', %5$s, 1) || substr('QRTV', %6$s, 1) || '-QQ'
            || substr('QRTV', n, 1),
          '%4$s', status_since, created_at, practice_id, '%2$s', status_since
        FROM transfers.request, generate_series(1, %3$s) n WHERE id = '%1$s'\
        """
            .formatted(
                practice.request(),
                route,
                count,
                status,
                route.ordinal() + 1,
                practice == both.one() ? 1 : 2));
  }

  private static List<Map<String, Object>> rows(int usb, int paper, int messaging, int other) {
    return List.of(
        Map.of("route", "USB", "count", usb),
        Map.of("route", "PAPER", "count", paper),
        Map.of("route", "SECURE_MESSAGING", "count", messaging),
        Map.of("route", "OTHER", "count", other));
  }

  /** Nothing else is in the answer, so nobody can find out which Requests they were. */
  @Test
  void theSuperAdminSeesFourNumbersOfOnePractice() {
    assertThat(see(both.one().id()).jsonPath().getList("")).isEqualTo(rows(0, 0, 0, 0));
    arrived(both.one(), Route.USB, 2, "COMPLETE");
    arrived(both.one(), Route.PAPER, 1, "COMPLETE");
    // More files were asked for since. It still arrived like this once.
    arrived(both.one(), Route.OTHER, 1, "OPENED");
    arrived(both.other(), Route.SECURE_MESSAGING, 3, "COMPLETE");
    var seen = see(both.one().id());
    seen.then().statusCode(200);
    assertThat(seen.jsonPath().getList("")).isEqualTo(rows(2, 1, 0, 1));
    assertThat(see(both.other().id()).jsonPath().getList("")).isEqualTo(rows(0, 0, 3, 0));
  }

  /** A later release can know more routes, and the sum stays right when this one runs again. */
  @Test
  void aRouteThatOnlyALaterReleaseKnowsCountsAsAnother() {
    arrived(both.one(), Route.USB, 1, "COMPLETE");
    arrived(both.one(), Route.PAPER, 2, "COMPLETE");
    arrived(both.one(), Route.OTHER, 1, "COMPLETE");
    var check = "ALTER TABLE transfers.request %s CONSTRAINT request_arrived_by_check %s";
    var rule =
        helper
            .asAdministrator(
                "SELECT pg_get_constraintdef(oid) FROM pg_constraint"
                    + " WHERE conname = 'request_arrived_by_check'")
            .getFirst();
    helper.asAdministrator(check.formatted("DROP", ""));
    try {
      helper.asAdministrator(
          "UPDATE transfers.request SET arrived_by = 'INVENTED' WHERE arrived_by = 'PAPER'");
      assertThat(see(both.one().id()).jsonPath().getList("")).isEqualTo(rows(1, 0, 0, 3));
    } finally {
      helper.asAdministrator(
          "UPDATE transfers.request SET arrived_by = 'OTHER' WHERE arrived_by = 'INVENTED'");
      helper.asAdministrator(check.formatted("ADD", rule));
    }
  }

  @Test
  void nobodyElseSeesThem() {
    for (var role : List.of("PRACTICE_ADMIN", "STAFF")) {
      var session = practices.sessionOf(practices.person(both.one(), role));
      for (var practice : List.of(both.one().id(), both.other().id(), UUID.randomUUID())) {
        getIn(session, path(practice)).then().statusCode(403).body("code", equalTo("not-allowed"));
      }
    }
    assertThat(getIn("nothing", path(both.one().id())).statusCode()).isEqualTo(401);
    var entry = SignInHelper.startHelping(superAdmin, both.one().id());
    var helping = SignInHelper.callHelping(superAdmin, entry, "GET", path(both.one().id()), null);
    assertThat(helping.statusCode()).as(helping.asString()).isIn(403, 404);
  }

  /** With the role of the program, in every place from which it asks. */
  @Test
  void theFunctionGivesNumbersToTheProgramAndTheTableGivesNothing() {
    arrived(both.one(), Route.USB, 2, "COMPLETE");
    assertThat(numbers.of(both.one().id()))
        .containsExactlyInAnyOrderEntriesOf(
            Map.of(Route.USB, 2L, Route.PAPER, 0L, Route.SECURE_MESSAGING, 0L, Route.OTHER, 0L));
    assertThat(numbers.of(UUID.randomUUID()).values()).containsOnly(0L);
    for (var scope : List.of(PracticeScope.PLATFORM, PracticeScope.helping(both.one().id()))) {
      assertThat(
              transactions.<Integer>run(
                  scope,
                  connection -> {
                    try (var question = connection.createStatement();
                        var answer =
                            question.executeQuery(
                                "SELECT count(arrived_by) FROM transfers.request")) {
                      answer.next();
                      return answer.getInt(1);
                    }
                  }))
          .isZero();
    }
  }
}
