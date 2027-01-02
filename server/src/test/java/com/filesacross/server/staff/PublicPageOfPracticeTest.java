package com.filesacross.server.staff;

import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.TwoPractices.pageAddressOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.History;
import com.filesacross.core.pages.PublicBodies;
import com.filesacross.core.pages.PublicPageResult;
import com.filesacross.core.pages.PublicPages;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.ThrowingSupplier;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.util.PSQLException;

/**
 * A Practice Admin switches the public page on and off, and the Super Admin adds addresses (Story
 * 7.2).
 */
@ServerTest
class PublicPageOfPracticeTest {

  private static final String ADDRESS = "invented-street-clinic";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject PublicBodies bodies;
  @Inject PublicPages pages;

  private Both both;
  private Person admin;
  private String session;
  private String other;
  private String superAdmin;

  /** Both are checked, and neither had a page before. */
  @BeforeEach
  void twoPractices() {
    helper.startEmpty();
    superAdmin = helper.signedIn(helper.account());
    both = practices.add();
    practices.forgetPublicPages();
    practices.checkCompletely(both.one(), "0255501199");
    practices.checkCompletely(both.other(), "0255501188");
    admin = practices.person(both.one(), "PRACTICE_ADMIN");
    session = practices.sessionOf(admin);
    other = practices.sessionOf(both.other(), "PRACTICE_ADMIN", null);
    helper.asAdministrator("TRUNCATE core.history");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  // What the pages send

  private static String path(Practice practice) {
    return "/api/staff/practices/%s/public-page".formatted(practice.id());
  }

  private Response see() {
    return getIn(session, path(both.one()));
  }

  private static Response switchOn(String session, Practice practice, int version, String address) {
    var form = new HashMap<String, Object>();
    form.put("version", version);
    if (address != null) {
      form.put("address", address);
    }
    return postIn(session, path(practice) + "/on", form);
  }

  private Response switchOn(int version, String address) {
    return switchOn(session, both.one(), version, address);
  }

  private Response switchOff(int version) {
    return postIn(session, path(both.one()) + "/off", Map.of("version", version));
  }

  private Response add(String session, Practice practice, String address) {
    return postIn(session, path(practice) + "/addresses", Map.of("address", address));
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  /** Everything that is stored about pages. */
  private List<String> stored() {
    return Stream.of("public_page", "public_page_address")
        .flatMap(table ->
            helper
                .asAdministrator("SELECT t::text FROM core.%s t ORDER BY 1".formatted(table))
                .stream())
        .toList();
  }

  /** What was done. What was only tried is in {@link #refused}. */
  private List<String> entries() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details -> 'PUBLIC_PAGE_ADDRESS')
        FROM core.history WHERE type LIKE 'PUBLIC_PAGE%' AND type NOT LIKE '%REFUSED'
        ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """);
  }

  private List<String> refused() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', actor_kind, subject_id, details) FROM core.history
        WHERE type = 'PUBLIC_PAGE_ADDRESS_REFUSED'\
        """);
  }

  private String emails() {
    return helper.asAdministrator("SELECT count(*) FROM core.email").getFirst();
  }

  // OFF, NOT_CHECKED

  @Test
  void aNewPracticeHasNoPageAndAProposalFromItsCheckedName() {
    see()
        .then()
        .statusCode(200)
        .body("available", equalTo(true))
        .body("on", equalTo(false))
        .body("version", equalTo(0))
        .body("addresses", empty())
        .body("start", equalTo("secure.localhost:15174/p/"))
        .body("stopped", nullValue())
        .body("missingChecks", empty())
        .body("proposal", equalTo("invented-practice-one"));
    assertThat(stored()).isEmpty();
  }

  @Test
  void withoutAllChecksItCannotBeSwitchedOn() {
    helper.asAdministrator("DELETE FROM core.practice_check");
    see()
        .then()
        .statusCode(200)
        .body("missingChecks", contains("ABN", "LISTING", "CALL"))
        .body("proposal", nullValue())
        .body("checked", nullValue());
    assertRefused(switchOn(0, ADDRESS), 403, "practice-not-checked");
    // Nor is it enough that they counted once.
    practices.check(both.one(), "0255501177");
    assertRefused(switchOn(0, ADDRESS), 403, "practice-not-checked");
    assertThat(stored()).isEmpty();
    assertThat(entries()).isEmpty();
  }

  // ON, AGAIN

  @Test
  void thePageIsSwitchedOnAtTheChosenAddress() {
    var emails = emails();
    switchOn(0, ADDRESS)
        .then()
        .statusCode(200)
        .body("on", equalTo(true))
        .body("version", equalTo(1))
        .body("addresses", hasSize(1))
        .body("addresses[0].address", equalTo(ADDRESS))
        .body("addresses[0].link", equalTo("http://secure.localhost:15174/p/" + ADDRESS))
        .body("addresses[0].byPractice", equalTo(true))
        .body("checked.name", equalTo(both.one().name()))
        .body("checked.phone", equalTo("0255501199"));
    assertThat(entries()).hasSize(1).first().asString().contains("SWITCHED_ON PERSON", ADDRESS);
    getIn(session, "/api/staff/practices/%s/details/history".formatted(both.one().id()))
        .then()
        .statusCode(200)
        .body("changes[0].kind", equalTo("PUBLIC_PAGE_SWITCHED_ON"))
        .body("changes[0].values[0].what", equalTo("PUBLIC_PAGE_ADDRESS"))
        .body("changes[0].values[0].before", nullValue())
        .body("changes[0].values[0].after", equalTo(ADDRESS));
    // Nobody gets an email about it, now or about what follows.
    assertThat(emails()).isEqualTo(emails);
    add(superAdmin, both.one(), "new-name-clinic").then().statusCode(200);
    assertThat(emails()).isEqualTo(emails);
    switchOff(1).then().statusCode(200);
    assertThat(emails()).isEqualTo(emails);
  }

  /** Only who can choose an address at this moment. */
  @Test
  void anAddressIsProposedOnlyBeforeTheFirstOne() {
    see().then().body("proposal", equalTo("invented-practice-one"));
    getIn(superAdmin, path(both.one()) + "/addresses").then().body("proposal", nullValue());
    switchOff(0).then().statusCode(200).body("proposal", nullValue());
    switchOn(0, ADDRESS).then().statusCode(200).body("proposal", nullValue());
    see().then().body("proposal", nullValue());
    switchOff(1).then().statusCode(200).body("proposal", nullValue());
    see().then().body("proposal", nullValue());
  }

  @Test
  void afterItWasOffItComesBackAtTheSameAddress() {
    switchOn(0, ADDRESS).then().statusCode(200);
    switchOff(1)
        .then()
        .statusCode(200)
        .body("on", equalTo(false))
        .body("version", equalTo(2))
        .body("addresses[0].address", equalTo(ADDRESS));
    switchOn(2, null)
        .then()
        .statusCode(200)
        .body("on", equalTo(true))
        .body("version", equalTo(3))
        .body("addresses", hasSize(1));
    assertThat(entries()).hasSize(3).allSatisfy(one -> assertThat(one).contains(ADDRESS));
  }

  // CHANGE

  @Test
  void anAddressInUseIsNeverChangedByThePractice() throws SQLException {
    switchOn(0, ADDRESS).then().statusCode(200);
    var before = stored();
    assertRefused(switchOn(1, "another-address"), 409, "public-page-changed");
    assertThat(stored()).isEqualTo(before);
    switchOff(1).then().statusCode(200);
    before = stored();
    assertRefused(switchOn(2, "another-address"), 409, "public-page-changed");
    assertThat(stored()).isEqualTo(before);
    // Nor by a program with a mistake: it chooses once, and only the Super Admin adds another one.
    assertRefusedByTheDatabase("NULL", "23505", "public_page_address_one_choice");
    assertRefusedByTheDatabase(
        "'%s'".formatted(admin.id()), "23514", "public_page_address_only_platform");
  }

  private void assertRefusedByTheDatabase(String by, String state, String constraint) {
    assertThatThrownBy(() ->
            transactions.run(
                PracticeScope.of(both.one().id()),
                connection -> {
                  try (var change = connection.createStatement()) {
                    return change.executeUpdate(
                        """
                        INSERT INTO core.public_page_address (address, page_id, added_at, added_by)
                        SELECT 'another-address', id, now(), %s FROM core.public_page\
                        """
                            .formatted(by));
                  }
                }))
        .cause()
        .isInstanceOfSatisfying(
            PSQLException.class,
            error -> {
              assertThat(error.getSQLState()).isEqualTo(state);
              assertThat(error.getServerErrorMessage().getConstraint()).isEqualTo(constraint);
            });
  }

  @Test
  void theSuperAdminAddsAnAddressAndTheOldOneStays() {
    assertRefused(add(superAdmin, both.one(), "new-name-clinic"), 409, "public-page-changed");
    switchOn(0, ADDRESS).then().statusCode(200);
    for (var time = 0; time < 2; time++) {
      add(superAdmin, both.one(), "new-name-clinic")
          .then()
          .statusCode(200)
          .body("version", equalTo(1))
          .body("on", equalTo(true))
          .body("addresses.address", hasItems("new-name-clinic", ADDRESS))
          .body("addresses", hasSize(2))
          .body("addresses.find { it.address == 'new-name-clinic' }.byPractice", equalTo(false));
    }
    assertThat(entries()).hasSize(2).last().asString().contains("ADDRESS_ADDED", "new-name-clinic");
    getIn(session, "/api/staff/practices/%s/details/history".formatted(both.one().id()))
        .then()
        .body("changes.find { it.kind == 'PUBLIC_PAGE_ADDRESS_ADDED' }.by", equalTo("FILESACROSS"))
        .body("changes.find { it.kind == 'PUBLIC_PAGE_ADDRESS_ADDED' }.name", nullValue());
    // The practice sees both, and still chooses nothing.
    see().then().body("addresses", hasSize(2));
    assertRefused(switchOn(1, "new-name-clinic"), 409, "public-page-changed");
  }

  /** Nothing is stored, because people who type it get to the page anyway. */
  @Test
  void anAddressThatLooksLikeOneOfThePageOpensItAlready() {
    switchOn(0, "modern-care").then().statusCode(200);
    add(superAdmin, both.one(), "dr-lee").then().statusCode(200);
    var before = stored();
    for (var typed : List.of("modem-care", "moderncare", "m0dern-care", "drlee")) {
      assertRefused(add(superAdmin, both.one(), typed), 409, "address-opens-page");
    }
    assertThat(stored()).isEqualTo(before);
    assertThat(entries()).hasSize(2);
    assertThat(refused()).isEmpty();
    // For another practice, it is one that can't be used.
    switchOn(other, both.other(), 0, "corner-clinic").then().statusCode(200);
    assertRefused(add(superAdmin, both.other(), "modem-care"), 422, "address-not-free");
  }

  /** The private command reset the Super Admin after the gate had let the request in. */
  @Test
  void aSuperAdminWhoIsResetWhileWaitingAddsNothing() throws Exception {
    switchOn(0, ADDRESS).then().statusCode(200);
    var before = stored();
    var answer =
        helper.whileOneWaits(
            "SELECT 1 FROM core.practice FOR UPDATE",
            () -> add(superAdmin, both.one(), "new-name-clinic"),
            () -> helper.asAdministrator("DELETE FROM core.session WHERE practice_id IS NULL"));
    assertRefused(answer, 401, "not-signed-in");
    assertThat(stored()).isEqualTo(before);
    assertThat(entries()).hasSize(1);
  }

  @Test
  void theNewestAddressComesFirst() {
    switchOn(0, ADDRESS).then().statusCode(200);
    clock.forward(Duration.ofSeconds(1));
    add(superAdmin, both.one(), "new-name-clinic")
        .then()
        .body("addresses.address", contains("new-name-clinic", ADDRESS));
  }

  @Test
  void theSuperAdminSeesWhetherAPracticeHasAPage() {
    var all = path(both.one()) + "/addresses";
    getIn(superAdmin, all).then().statusCode(200).body("addresses", empty());
    switchOn(0, ADDRESS).then().statusCode(200);
    getIn(superAdmin, all)
        .then()
        .statusCode(200)
        .body("on", equalTo(true))
        .body("addresses.address", contains(ADDRESS));
    assertRefused(
        getIn(
            superAdmin,
            "/api/staff/practices/%s/public-page/addresses".formatted(UUID.randomUUID())),
        404,
        "not-found");
    assertRefused(
        postIn(
            superAdmin,
            "/api/staff/practices/%s/public-page/addresses".formatted(UUID.randomUUID()),
            Map.of("address", "new-name-clinic")),
        404,
        "not-found");
  }

  // ADDRESS_WRONG

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "Invented-Clinic | invented-clinic",
        "ab | ab-2",
        "caf\u00e9-clinic | cafe-clinic",
        "two--hyphens | two-hyphens",
        "-clinic- | clinic",
        "Smith & Sons | smith-and-sons",
        "12345 | practice-12345"
      })
  void anAddressOfAnotherShapeIsRefusedWithTheCorrectedOne(String typed, String proposal) {
    var refused = switchOn(0, typed);
    assertRefused(refused, 422, "address-misshapen");
    assertThat(stored()).isEmpty();
    assertThat(entries()).isEmpty();
    var proposed = refused.jsonPath().getString("proposal");
    assertThat(proposed).isEqualTo(proposal);
    switchOn(0, proposed).then().statusCode(200);
  }

  @Test
  void anEmptyAddressIsRefusedToo() {
    for (var typed : new String[] {null, "", "  ", "a".repeat(61)}) {
      assertRefused(switchOn(0, typed), 422, "address-misshapen");
    }
    assertThat(stored()).isEmpty();
  }

  /** Nobody hears whether an address is ours or belongs to somebody. */
  @Test
  void takenAndReservedAddressesHaveTheSameAnswer() {
    switchOn(other, both.other(), 0, "corner-clinic").then().statusCode(200);
    var before = stored();
    for (var typed :
        List.of(
            "corner-clinic",
            // Alike.
            "cornerclinic",
            "comer-clinic",
            "c0rner-c11nic",
            "medicare",
            "my-health-record",
            "support-clinic",
            "filesacross-clinic",
            "fi1esacr0ss")) {
      var refused = switchOn(0, typed);
      assertRefused(refused, 422, "address-not-free");
      var proposal = refused.jsonPath().getString("proposal");
      assertThat(refused.asString().replace(proposal, "-"))
          .as(typed)
          .isEqualTo(
              "{\"type\":\"about:blank\",\"status\":422,\"code\":\"address-not-free\","
                  + "\"proposal\":\"-\"}");
      assertThat(
              helper.asAdministrator(
                  "SELECT found_address FROM core.taken_addresses(ARRAY['%s'])"
                      .formatted(proposal)))
          .isEmpty();
      assertThat(stored()).isEqualTo(before);
    }
    var proposal = switchOn(0, "corner-clinic").jsonPath().getString("proposal");
    switchOn(0, proposal).then().statusCode(200);
  }

  /** Names of public bodies, also inside a word, and what pages like ours are called. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "mymedicare",
        "medicare-online",
        "ahpraonline",
        "my-health-records",
        "services-australia",
        "servicesaustraliahelp",
        "ndis",
        "ndis-clinic",
        "health-gov-au",
        "health-nsw-gov-au",
        "nsw-health",
        "nswhealthclinic",
        "qld-health",
        "queensland-health",
        "sa-health",
        "wa-health",
        "act-health",
        "nt-health",
        "tas-health",
        "vic-health",
        "sign-in",
        "signin",
        "my-account",
        "security"
      })
  void whatPeopleCouldTakeForSomebodyElseIsReserved(String typed) {
    assertRefused(switchOn(0, typed), 422, "address-not-free");
    assertThat(stored()).isEmpty();
  }

  /** As names are written, so none has the shape of an address. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "Accountants Street Clinic | accountants-street-clinic",
        "Securo Medical | securo-medical",
        "Ndisha Family Practice | ndisha-family-practice",
        "Dr Mendis | dr-mendis",
        "Standish Health Centre | standish-health-centre",
        "Impact Health | impact-health",
        "Impacthealth Clinic | impacthealth-clinic",
        "Women's Health Nowra | womens-health-nowra",
        "Signal Hill Practice | signal-hill-practice",
        // Somebody would take these for a public body, so its name is left out.
        "Western NSW Health Centre | western-centre",
        "Dr Shahprakash Rooms | dr-rooms",
        "Remedicare Clinic | clinic"
      })
  void anHonestNameHasAGoodProposal(String name, String proposal) {
    var refused = switchOn(0, name);
    assertRefused(refused, 422, "address-misshapen");
    assertThat(refused.jsonPath().getString("proposal")).isEqualTo(proposal);
    helper.asAdministrator(
        "UPDATE core.practice_identity SET name = '%s'".formatted(name.replace("'", "''")));
    see().then().body("proposal", equalTo(proposal));
  }

  /** Its only letters are at its end, where a number would come. */
  @ParameterizedTest
  @CsvSource({"59, a", "50, -abcdefgh", "56, -abc"})
  void aLongAddressWithItsLettersAtTheEndHasAProposalToo(int digits, String end) {
    var address = "1".repeat(digits) + end;
    var states =
        List.of("NULL", "'NSW'").stream()
            .map("UPDATE core.practice SET state = %s, time_zone = 'Australia/Sydney'"::formatted)
            .toList();
    switchOn(other, both.other(), 0, address).then().statusCode(200);
    for (var state : states) {
      helper.asAdministrator(state);
      var refused = withinSomeSeconds(() -> switchOn(0, address));
      assertRefused(refused, 422, "address-not-free");
      assertThat(refused.jsonPath().getString("proposal")).startsWith("practice");
    }
    // The same as a checked name. The practice has another one since, so its checks are over.
    helper.asAdministrator(
        "UPDATE core.practice_identity SET name = '%s' WHERE practice_id = '%s'"
            .formatted(address, both.one().id()));
    for (var state : states) {
      helper.asAdministrator(state);
      var proposal = withinSomeSeconds(this::see).jsonPath().getString("proposal");
      assertThat(proposal).startsWith("practice");
      // Also when that one is gone.
      add(superAdmin, both.other(), proposal).then().statusCode(200);
      assertThat(withinSomeSeconds(this::see).jsonPath().getString("proposal"))
          .startsWith("practice")
          .isNotEqualTo(proposal);
    }
  }

  private static Response withinSomeSeconds(ThrowingSupplier<Response> call) {
    return assertTimeoutPreemptively(Duration.ofSeconds(20), call);
  }

  @Test
  void whenAllAreTakenNothingIsProposed() {
    switchOn(other, both.other(), 0, "corner-clinic").then().statusCode(200);
    helper.asAdministrator(
        """
        INSERT INTO core.public_page_address (address, page_id, added_at, added_by, practice_id)
        SELECT 'corner-clinic-' || number, page_id, added_at, gen_random_uuid(), practice_id
        FROM core.public_page_address, generate_series(2, 1001) number\
        """);
    helper.asAdministrator("UPDATE core.practice SET state = NULL");
    var refused = withinSomeSeconds(() -> switchOn(0, "corner-clinic"));
    assertRefused(refused, 422, "address-not-free");
    refused.then().body("proposal", nullValue());
    helper.asAdministrator("UPDATE core.practice_identity SET name = 'Corner Clinic'");
    var page = withinSomeSeconds(this::see);
    page.then().statusCode(200).body("proposal", nullValue());
  }

  /** As many as nobody needs. Each would say whether an address is free. */
  @Test
  void tooManyRefusedAddressesEndTheTriesForADay() {
    for (var count = 0; count < 15; count++) {
      assertRefused(switchOn(0, "Smith Clinic"), 422, "address-misshapen");
      assertRefused(switchOn(0, "medicare"), 422, "address-not-free");
    }
    var nextAt = clock.instant().plus(Duration.ofDays(1)).toString();
    for (var typed : List.of("Smith Clinic", "medicare", ADDRESS)) {
      switchOn(0, typed)
          .then()
          .statusCode(429)
          .body("code", equalTo("address-limit"))
          .body("nextAt", equalTo(nextAt))
          .body("proposal", nullValue());
    }
    assertThat(stored()).isEmpty();
    assertThat(refused()).hasSize(30).containsOnly("PERSON " + both.one().id() + " {}");
    // Another practice has its own, and the Super Admin shares those of the practice.
    switchOn(other, both.other(), 0, ADDRESS).then().statusCode(200);
    assertRefused(add(superAdmin, both.other(), "medicare"), 422, "address-not-free");
    clock.forward(Duration.ofDays(1));
    session = practices.sessionOf(admin);
    switchOn(0, "invented-other-clinic").then().statusCode(200);
  }

  /** What works isn't counted. The same page again isn't either, and always can be switched. */
  @Test
  void theLimitStopsNoPageThatHasItsAddress() throws Exception {
    helper.asAdministrator(
        """
        INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id,
          practice_id, details)
        SELECT gen_random_uuid(), 'PUBLIC_PAGE_ADDRESS_REFUSED', '%s', 'PERSON', '%s', '%s', '%s',
          '{}' FROM generate_series(1, 29)\
        """
            .formatted(clock.instant(), admin.id(), both.one().id(), both.one().id()));
    // Two at once: only one of them is the thirtieth.
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.practice FOR UPDATE",
            on(session, both.one(), "medicare"),
            on(session, both.one(), "medicare"));
    assertThat(List.of(answers.getFirst().get().statusCode(), answers.getLast().get().statusCode()))
        .containsExactlyInAnyOrder(422, 429);
    assertThat(refused()).hasSize(30);
    helper.asAdministrator("DELETE FROM core.history WHERE actor_id = '%s'".formatted(admin.id()));
    switchOn(0, ADDRESS).then().statusCode(200);
    for (var count = 0; count < 30; count++) {
      assertRefused(add(superAdmin, both.one(), "medicare"), 422, "address-not-free");
    }
    assertRefused(add(superAdmin, both.one(), "new-name-clinic"), 429, "address-limit");
    switchOff(1).then().statusCode(200);
    switchOn(2, null).then().statusCode(200);
  }

  /** The name is free, then it isn't, and then not with the state either. */
  @Test
  void theNextProposalIsWithTheStateAndThenWithANumber() {
    helper.asAdministrator(
        "UPDATE core.practice SET state = 'VIC', time_zone = 'Australia/Melbourne'");
    see().then().body("proposal", equalTo("invented-practice-one"));
    switchOn(other, both.other(), 0, "invented-practice-one").then().statusCode(200);
    see().then().body("proposal", equalTo("invented-practice-one-vic"));
    add(superAdmin, both.other(), "invented-practice-one-vic").then().statusCode(200);
    see().then().body("proposal", equalTo("invented-practice-one-2"));
    add(superAdmin, both.other(), "invented-practice-one-2").then().statusCode(200);
    see().then().body("proposal", equalTo("invented-practice-one-3"));
  }

  /** Whatever happens to the first practice, its address stays taken. */
  @Test
  void anAddressThatWasEverUsedIsNeverGivenAway() {
    switchOn(other, both.other(), 0, ADDRESS).then().statusCode(200);
    postIn(other, path(both.other()) + "/off", Map.of("version", 1)).then().statusCode(200);
    assertRefused(switchOn(0, ADDRESS), 422, "address-not-free");
    practices.switchOff(both.other());
    assertRefused(switchOn(0, ADDRESS), 422, "address-not-free");
    practices.suspend(both.other());
    assertRefused(switchOn(0, ADDRESS), 422, "address-not-free");
    helper.asAdministrator(
        "DELETE FROM core.practice_check WHERE practice_id = '%s'".formatted(both.other().id()));
    assertRefused(switchOn(0, ADDRESS), 422, "address-not-free");
    assertThatThrownBy(() ->
            helper.asAdministrator(
                "DELETE FROM core.public_page WHERE practice_id = '%s'"
                    .formatted(both.other().id())))
        .hasRootCauseInstanceOf(PSQLException.class);
  }

  // TWO_AT_ONCE, TWICE

  @ParameterizedTest
  @CsvSource({"corner-clinic,corner-clinic", "corner-clinic,comer-c1inic"})
  void twoPracticesNeverGetTheSameAddress(String first, String second) throws Exception {
    // Both wait for the same table, and then both go on together.
    var answers =
        helper.whileLocked(
            "LOCK TABLE core.public_page_address IN SHARE ROW EXCLUSIVE MODE",
            on(session, both.one(), first),
            on(other, both.other(), second));
    var codes =
        List.of(answers.getFirst().get().statusCode(), answers.getLast().get().statusCode());
    assertThat(codes).containsExactlyInAnyOrder(200, 422);
    assertThat(helper.asAdministrator("SELECT address FROM core.public_page_address")).hasSize(1);
    // The one who didn't get it has no page without an address.
    assertThat(helper.asAdministrator("SELECT id FROM core.public_page")).hasSize(1);
    assertThat(entries()).hasSize(1);
  }

  private static Callable<Response> on(String session, Practice practice, String address) {
    return () -> switchOn(session, practice, 0, address);
  }

  @Test
  void twoPracticeAdminsOfOnePracticeSwitchItOnOnce() throws Exception {
    helper.asAdministrator("UPDATE core.person SET role = 'PRACTICE_ADMIN' WHERE role = 'STAFF'");
    var second =
        helper
            .asAdministrator(
                "SELECT id FROM core.person WHERE practice_id = '%s' AND id <> '%s'"
                    .formatted(both.one().id(), admin.id()))
            .getFirst();
    var colleague = practices.sessionOf(new Person(UUID.fromString(second), null, null));
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.practice FOR UPDATE",
            on(session, both.one(), ADDRESS),
            on(colleague, both.one(), "another-address"));
    var codes =
        List.of(answers.getFirst().get().statusCode(), answers.getLast().get().statusCode());
    assertThat(codes).containsExactlyInAnyOrder(200, 409);
    assertThat(stored()).hasSize(2);
    assertThat(entries()).hasSize(1);
  }

  /** The answer was lost, so the same is sent again. */
  @Test
  void theSameAgainChangesNothing() {
    switchOn(0, ADDRESS).then().statusCode(200);
    var on = stored();
    switchOn(0, ADDRESS).then().statusCode(200).body("version", equalTo(1));
    assertThat(stored()).isEqualTo(on);
    assertThat(entries()).hasSize(1);
    switchOff(1).then().statusCode(200);
    var off = stored();
    switchOff(1).then().statusCode(200).body("version", equalTo(2));
    assertThat(stored()).isEqualTo(off);
    assertThat(entries()).hasSize(2);
  }

  /** An old window or a late request never undoes what somebody did since. */
  @Test
  void anOldWindowChangesNothing() {
    switchOn(0, ADDRESS).then().statusCode(200);
    switchOff(1).then().statusCode(200);
    var off = stored();
    assertRefused(switchOn(0, ADDRESS), 409, "public-page-changed");
    assertThat(stored()).isEqualTo(off);
    switchOn(2, null).then().statusCode(200);
    var on = stored();
    assertRefused(switchOff(1), 409, "public-page-changed");
    assertThat(stored()).isEqualTo(on);
    assertThat(entries()).hasSize(3);
  }

  @Test
  void aVersionIsNeeded() {
    for (var what : List.of("/on", "/off")) {
      assertRefused(
          postIn(session, path(both.one()) + what, Map.of("address", ADDRESS)), 400, "bad-request");
    }
  }

  // WHO

  @Test
  void staffSeesAndChangesNothing() {
    var staff = practices.sessionOf(both.one(), "STAFF", null);
    assertRefused(getIn(staff, path(both.one())), 403, "not-allowed");
    assertRefused(switchOn(staff, both.one(), 0, ADDRESS), 403, "not-allowed");
    assertRefused(add(staff, both.one(), ADDRESS), 403, "not-allowed");
    assertRefused(add(session, both.one(), ADDRESS), 403, "not-allowed");
  }

  @Test
  void whoeverHelpsSeesThePageAndItsChangesAndChangesNothing() {
    switchOn(0, ADDRESS).then().statusCode(200);
    var before = stored();
    var help = SignInHelper.startHelping(superAdmin, both.one().id());
    assertThat(SignInHelper.callHelping(superAdmin, help, "GET", path(both.one()), null).asString())
        .isEqualTo(see().asString());
    SignInHelper.callHelping(
            superAdmin,
            help,
            "GET",
            "/api/staff/practices/%s/details/history".formatted(both.one().id()),
            null)
        .then()
        .statusCode(200)
        .body("changes.kind", hasItems("PUBLIC_PAGE_SWITCHED_ON"));
    for (var what : List.of("/on", "/off", "/addresses")) {
      assertRefused(
          SignInHelper.callHelping(
              superAdmin,
              help,
              "POST",
              path(both.one()) + what,
              Map.of("version", 1, "address", "new-name-clinic")),
          403,
          "not-allowed");
    }
    assertThat(stored()).isEqualTo(before);
  }

  /** "On, but nobody can open it": the page says why, and nothing switches it off. */
  @Test
  void whyAPageThatIsOnCannotBeOpened() {
    switchOn(0, ADDRESS).then().statusCode(200);
    practices.switchOff(both.one());
    see().then().body("on", equalTo(true)).body("stopped", equalTo("NO_NEW_REQUESTS"));
    practices.suspend(both.one());
    getIn(superAdmin, path(both.one()) + "/addresses")
        .then()
        .body("on", equalTo(true))
        .body("stopped", equalTo("SUSPENDED"));
  }

  /** It says so of a page that is off, or was never on, too. */
  @Test
  void whatStopsAPageIsSaidBeforeItIsOn() {
    practices.switchOff(both.one());
    see()
        .then()
        .body("on", equalTo(false))
        .body("version", equalTo(0))
        .body("stopped", equalTo("NO_NEW_REQUESTS"));
  }

  /** CHECK_ENDED, as the practice sees it. */
  @Test
  void aChangedNumberKeepsThePageOnAndShowsBoth() {
    switchOn(0, ADDRESS).then().statusCode(200);
    helper.asAdministrator("UPDATE core.practice SET phone = '0255507777'");
    see()
        .then()
        .statusCode(200)
        .body("on", equalTo(true))
        .body("now.phone", equalTo("0255507777"))
        .body("checked.phone", equalTo("0255501199"));
  }

  /** CLOSED. A page that is on can still be switched off. */
  @Test
  void onAServerWithoutPublicPagesAPageCanOnlyBeSwitchedOff() {
    var closed =
        new PublicPages(transactions, new Gate(), () -> false, bodies, new History(clock), clock);
    var practice = both.one().id();
    var own = PracticeScope.of(practice);
    var who = SignedIn.with(admin.id(), session);
    var platform =
        SignedIn.with(
            UUID.fromString(
                helper
                    .asAdministrator("SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'")
                    .getFirst()),
            superAdmin);
    assertThat(closed.find(own).isOpenHere()).isFalse();
    assertThat(closed.find(own).proposal()).isNull();
    assertThat(closed.switchOn(own, who, practice, 0, ADDRESS))
        .isEqualTo(new PublicPageResult.PagesClosed());
    assertThat(stored()).isEmpty();

    switchOn(0, ADDRESS).then().statusCode(200);
    var before = stored();
    assertThat(closed.addAddress(platform, practice, "new-name-clinic"))
        .contains(new PublicPageResult.PagesClosed());
    assertThat(closed.addAddress(platform, UUID.randomUUID(), "new-name-clinic")).isEmpty();
    assertThat(stored()).isEqualTo(before);
    assertThat(closed.find(own).isOn()).isTrue();
    assertThat(closed.switchOff(own, who, practice, 1))
        .isInstanceOfSatisfying(
            PublicPageResult.Done.class, done -> assertThat(done.page().isOn()).isFalse());
    assertThat(closed.switchOn(own, who, practice, 2, null))
        .isEqualTo(new PublicPageResult.PagesClosed());
    // The same people can do it where pages are open.
    assertThat(pages.addAddress(platform, practice, "new-name-clinic"))
        .containsInstanceOf(PublicPageResult.Done.class);
  }

  // The practice doesn't wait for strangers either

  @Test
  void switchingOffWaitsForNoVisitor() throws SQLException {
    helper.startEmpty();
    both = practices.add();
    practices.checkCompletely(both.one(), "0255501199");
    practices.openPage(both.one());
    session = practices.sessionOf(both.one(), "PRACTICE_ADMIN", null);
    helper.whileHeld(
        """
        SELECT 1 FROM core.page_visit FOR UPDATE;
        INSERT INTO core.page_visit (id, page_id, token_hash, started_at, ends_at, practice_id)
        SELECT gen_random_uuid(), id, sha256('invented'), now(), now() + interval '1 hour',
          practice_id FROM core.public_page\
        """,
        () ->
            switchOff(1)
                .then()
                .statusCode(200)
                .body("addresses[0].address", equalTo(pageAddressOf(both.one()))));
  }
}
