package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.COOKIE;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.STAFF_HOST;
import static com.filesacross.server.testing.TwoPractices.ABN;
import static com.filesacross.server.testing.TwoPractices.OTHER_ABN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;

import com.filesacross.core.database.Transactions;
import com.filesacross.core.history.History;
import com.filesacross.core.practices.NewPracticeResult;
import com.filesacross.core.practices.Practices;
import com.filesacross.core.practices.Practices.NewPractice;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.server.testing.AuthenticatorApp;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.postgresql.ds.PGSimpleDataSource;

/** Creating and listing practices. */
@ServerTest
class PracticesTest {

  private static final String PATH = "/api/staff/practices";
  private static final String NAME = remember("Invented Harbour Practice");
  private static final String OTHER_NAME = remember("Invented Hill Practice");

  /** While another transaction holds it, every new practice waits. */
  private static final String LOCK =
      "SELECT pg_advisory_xact_lock(hashtext('filesacross new practice'))";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Practices allPractices;
  @Inject DataSource dataSource;

  private AuthenticatorApp app;
  private String session;

  @BeforeEach
  void signedIn() {
    helper.startEmpty();
    app = helper.account();
    session = helper.signedIn(app);
    helper.asAdministrator("TRUNCATE core.history");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private Response create(UUID form, String name, String abn, List<UUID> shown) {
    var body = new HashMap<String, Object>();
    body.put("form", form);
    body.put("name", name);
    body.put("abn", abn);
    body.put("sharesAbnWith", shown);
    return postIn(session, PATH, body);
  }

  private Response create(String name, String abn) {
    return create(UUID.randomUUID(), name, abn, List.of());
  }

  private Response list() {
    return Sites.on(STAFF_HOST).header("Cookie", COOKIE + "=" + session).get(PATH);
  }

  private void assertPractices(String count) {
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.practice")).containsExactly(count);
  }

  @Test
  void aNewPracticeIsListedAsNotCheckedWithRecordTransfersOn() {
    list().then().statusCode(200).body("practices", hasSize(0));

    var created = create(NAME, ABN);

    created.then().statusCode(201).body("name", equalTo(NAME)).body("abn", equalTo(ABN));
    list()
        .then()
        .statusCode(200)
        .body("practices", hasSize(1))
        .body("practices[0].id", equalTo(created.jsonPath().getString("id")))
        .body("practices[0].name", equalTo(NAME))
        .body("practices[0].abn", equalTo(ABN))
        .body("practices[0].check", equalTo("NOT_CHECKED"))
        .body("practices[0].switchedOn", contains("TRANSFERS"))
        .body("practices[0].createdAt", equalTo(clock.instant().toString()));
  }

  @Test
  void theHistoryOfThePracticeSaysWhoCreatedItAndWhen() {
    var id = create(NAME, ABN).jsonPath().getString("id");

    var person = helper.asAdministrator("SELECT id FROM core.person").getFirst();
    assertThat(
            helper.asAdministrator(
                """
                SELECT concat_ws(' ', type, actor_kind, actor_id, subject_id, practice_id,
                  happened_at = '%s', details) FROM core.history\
                """
                    .formatted(clock.instant())))
        .containsExactly("PRACTICE_CREATED PERSON %s %s %s t {}".formatted(person, id, id));
  }

  @Test
  void theListIsSortedByName() {
    create(OTHER_NAME, OTHER_ABN);
    create(NAME.toLowerCase(Locale.ROOT), ABN);

    list().then().body("practices.name", contains(NAME.toLowerCase(Locale.ROOT), OTHER_NAME));
  }

  /** ABN_SPACES. */
  @Test
  void spacesAreNotStored() {
    create("\u00a0 Invented   Harbour\tPractice \u200b", " 47 999 999 901 ")
        .then()
        .statusCode(201)
        .body("name", equalTo(NAME))
        .body("abn", equalTo(ABN));
  }

  /** Copied text can have marks inside words that nobody sees. */
  @Test
  void whatNobodySeesIsNotStored() {
    create("\u200eInvented Har\u00adbour\u200b\r\n Prac\ufefftice\u0007", ABN)
        .then()
        .statusCode(201)
        .body("name", equalTo(NAME));
    create("\u00ad\u200b", ABN).then().statusCode(422).body("code", equalTo("name-missing"));
    create("\u3164 -", ABN).then().statusCode(422).body("code", equalTo("name-missing"));
  }

  @Test
  void theListSaysWhatIsSwitchedOnInEachPractice() {
    var both = practices.add();
    practices.switchOff(both.other());

    list()
        .then()
        .statusCode(200)
        .body("practices.name", contains(both.one().name(), both.other().name()))
        .body("practices[0].switchedOn", contains("TRANSFERS"))
        .body("practices[1].switchedOn", hasSize(0));
  }

  /** ABN_BAD, and a name that can't be used. */
  @ParameterizedTest
  @CsvSource({
    "Invented, 47999999902, abn-wrong",
    "Invented, 4799999990, abn-not-11-digits",
    "Invented, 479999999O1, abn-not-11-digits",
    "Invented, , abn-not-11-digits",
    "'  ', 47999999901, name-missing",
    ", 47999999901, name-missing"
  })
  void somethingWrongCreatesNothingAndSaysWhy(String name, String abn, String code) {
    create(name, abn).then().statusCode(422).body("code", equalTo(code));
    assertPractices("0");
    assertThat(helper.history()).isEmpty();
  }

  @Test
  void aNameHasAtMost200Characters() {
    // A letter that Java counts as two.
    create("\ud801\udc37".repeat(201), ABN)
        .then()
        .statusCode(422)
        .body("code", equalTo("name-too-long"));
    create("\ud801\udc37".repeat(200), ABN).then().statusCode(201);
  }

  @Test
  void aFormWithoutItsIdOrWhatWasShownIsABadRequest() {
    create(null, NAME, ABN, List.of()).then().statusCode(400);
    create(UUID.randomUUID(), NAME, ABN, null).then().statusCode(400);
    postIn(session, PATH, "{\"form\": \"invented\"}").then().statusCode(400);
    assertPractices("0");
  }

  /** ABN_IN_USE: the person says which practices the warning named. */
  @Test
  void anAbnInUseNamesThePracticesAndCanBeShared() {
    var first = idIn(create(NAME, ABN));
    var form = UUID.randomUUID();

    create(form, OTHER_NAME, ABN, List.of())
        .then()
        .statusCode(409)
        .contentType("application/problem+json")
        .body("code", equalTo("abn-in-use"))
        .body("status", equalTo(409))
        .body("practices", hasSize(1))
        .body("practices[0].name", equalTo(NAME))
        .body("practices[0].id", equalTo(first.toString()));
    create(form, OTHER_NAME, ABN, List.of(UUID.randomUUID())).then().statusCode(409);
    assertPractices("1");

    var second = idIn(create(form, OTHER_NAME, ABN, List.of(first)));
    // Whoever has seen only one of them is told about both.
    create(UUID.randomUUID(), "Third", ABN, List.of(second))
        .then()
        .statusCode(409)
        .body("practices.name", contains(NAME, OTHER_NAME));
    assertPractices("2");
    create(UUID.randomUUID(), "Third", ABN, List.of(first, second)).then().statusCode(201);
  }

  /** Both people were told about the first practice, and not about each other. */
  @Test
  void aPracticeThatCameAfterTheWarningGivesANewOne() throws Exception {
    var first = idIn(create(NAME, ABN));
    var answers =
        helper.whileLocked(
            LOCK,
            () -> create(UUID.randomUUID(), OTHER_NAME, ABN, List.of(first)),
            () -> create(UUID.randomUUID(), "Third", ABN, List.of(first)));

    var warned =
        answers.getFirst().get().statusCode() == 409
            ? answers.getFirst().get()
            : answers.getLast().get();
    warned
        .then()
        .statusCode(409)
        .body("practices", hasSize(2))
        .body("practices.name", hasItem(NAME));
    assertPractices("2");
  }

  private static UUID idIn(Response created) {
    created.then().statusCode(201);
    return UUID.fromString(created.jsonPath().getString("id"));
  }

  /** The practice is there, so nothing afterwards may turn the answer into a problem. */
  @Test
  void theAnswerNeedsNothingAfterThePracticeIsStored() {
    var connections = new AtomicInteger();
    var once =
        new PGSimpleDataSource() {
          private static final long serialVersionUID = 1L;

          @Override
          public Connection getConnection() throws SQLException {
            if (connections.incrementAndGet() > 1) {
              throw new SQLException("invented", "08006");
            }
            return dataSource.getConnection();
          }
        };
    var person = UUID.fromString(helper.asAdministrator("SELECT id FROM core.person").getFirst());
    clock.forward(Duration.ofNanos(1_234_567));

    var result =
        new Practices(new Transactions(once), new History(clock), clock)
            .create(
                SignedIn.with(person, session),
                new NewPractice(UUID.randomUUID(), NAME, ABN, Set.of()));

    assertThat(connections).hasValue(1);
    assertThat(result).isEqualTo(new NewPracticeResult.Created(allPractices.list().getFirst()));
  }

  /** CREATE_TWICE: after an answer that got lost. */
  @Test
  void theSameFormSentAgainGivesTheSamePractice() {
    var form = UUID.randomUUID();
    var first = create(form, NAME, ABN, List.of());
    clock.forward(Duration.ofMinutes(1));

    var again = create(form, NAME, ABN, List.of());

    again.then().statusCode(201);
    assertThat(again.asString()).isEqualTo(first.asString());
    assertPractices("1");
    assertThat(helper.history()).containsExactly("PRACTICE_CREATED PERSON");
  }

  @Test
  void theSameFormWithOtherDetailsSaysWhatItCreated() {
    var form = UUID.randomUUID();
    create(form, NAME, ABN, List.of()).then().statusCode(201);

    for (var other :
        List.of(
            create(form, OTHER_NAME, ABN, List.of()), create(form, NAME, OTHER_ABN, List.of()))) {
      other
          .then()
          .statusCode(409)
          .body("code", equalTo("form-used"))
          .body("practices.name", contains(NAME));
    }
    assertPractices("1");
  }

  @Test
  void theSameFormTwiceAtOnceMakesOnePractice() throws Exception {
    var form = UUID.randomUUID();
    var answers =
        helper.whileLocked(
            LOCK,
            () -> create(form, NAME, ABN, List.of()),
            () -> create(form, NAME, ABN, List.of()));

    for (var answer : answers) {
      answer.get().then().statusCode(201);
    }
    assertThat(answers.getFirst().get().asString()).isEqualTo(answers.getLast().get().asString());
    assertPractices("1");
  }

  @Test
  void twoFormsWithOneAbnAtOnceCannotMissEachOther() throws Exception {
    var answers = helper.whileLocked(LOCK, () -> create(NAME, ABN), () -> create(OTHER_NAME, ABN));

    assertThat(List.of(answers.getFirst().get().statusCode(), answers.getLast().get().statusCode()))
        .containsExactlyInAnyOrder(201, 409);
    assertPractices("1");
  }

  @Test
  void nobodyElseCreatesOrListsPractices() {
    var practice = practices.add().one();
    var sessions =
        Map.of(
            "",
            401,
            practices.sessionOf(practice, "PRACTICE_ADMIN", null),
            403,
            practices.sessionOf(practice, "STAFF", null),
            403);
    var right = session;
    sessions.forEach((token, status) -> {
      session = token;
      list().then().statusCode(status);
      create(NAME, ABN).then().statusCode(status);
    });
    session = right;
    assertPractices("2");
    list().then().statusCode(200).body("practices", hasSize(2));
  }
}
