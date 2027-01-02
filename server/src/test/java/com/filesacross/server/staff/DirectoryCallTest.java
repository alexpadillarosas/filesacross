package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.directory.Addresses;
import com.filesacross.transfers.directory.SendingAddress;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Confirming the email address of an Old Practice (Story 3.1). */
@ServerTest
class DirectoryCallTest {

  private static final String ADMIN = "PRACTICE_ADMIN";
  private static final String STAFF = "STAFF";
  private static final String ADDRESS = remember("records@old-harbour.example");
  private static final String OTHER_ADDRESS = remember("desk@old-harbour.example");
  private static final String LISTING = "https://listing.example/harbour";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;

  private Both both;
  private Person admin;
  private Person staff;
  private Person otherStaff;
  private String asAdmin;
  private String asStaff;
  private String asOtherStaff;

  /** The Practice Admin of the first practice added this one. */
  private UUID own;

  /** The other practice added it. */
  private UUID theirs;

  @BeforeEach
  void twoCheckedPractices() {
    helper.startEmpty();
    both = practices.add();
    practices.checkCompletely(both.one(), "0255501199");
    practices.checkCompletely(both.other(), "0255501188");
    admin = practices.person(both.one(), ADMIN);
    staff = practices.person(both.one(), STAFF);
    otherStaff = practices.person(both.other(), STAFF);
    asAdmin = practices.sessionOf(admin);
    asStaff = practices.sessionOf(staff);
    asOtherStaff = practices.sessionOf(otherStaff);
    own = both.one().directoryEntry();
    theirs = both.other().directoryEntry();
    helper.asAdministrator("TRUNCATE core.history, transfers.directory_call");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private static String path(Practice practice, String what) {
    return "/api/staff/practices/%s/directory/%s".formatted(practice.id(), what);
  }

  private static Map<String, Object> details(String email) {
    return new HashMap<>(Map.of("called", true, "listing", LISTING, "email", email));
  }

  private static Map<String, Object> form(Person who, String email) {
    return new HashMap<>(
        Map.of("form", UUID.randomUUID(), "typedBy", who.email(), "details", details(email)));
  }

  private Response record(String session, Practice practice, UUID entry, Object form) {
    return postIn(session, path(practice, "entries/%s/calls".formatted(entry)), form);
  }

  private Response adminCalls(UUID entry, String email) {
    return record(asAdmin, both.one(), entry, form(admin, email));
  }

  private Response staffCalls(UUID entry, String email) {
    return record(asStaff, both.one(), entry, form(staff, email));
  }

  private Response othersCall(UUID entry, String email) {
    return record(asOtherStaff, both.other(), entry, form(otherStaff, email));
  }

  /** By the Practice Admin, who added the entry. */
  private String waitingCall() {
    var answer = adminCalls(own, ADDRESS);
    answer.then().statusCode(200).body("address", equalTo("WAITS_FOR_SECOND_PERSON"));
    return answer.jsonPath().getString("call.id");
  }

  private Response decide(String session, Person who, String call, boolean listed) {
    return postIn(
        session,
        path(both.one(), "calls/%s/decide".formatted(call)),
        Map.of("listed", listed, "pressedBy", who.email()));
  }

  private Response staffDecide(String call, boolean listed) {
    return decide(asStaff, staff, call, listed);
  }

  private Response superAdminDecides(
      String session, Practice practice, String call, boolean listed) {
    return postIn(
        session,
        "/api/staff/directory/calls/%s/%s/decide".formatted(practice.id(), call),
        Map.of("listed", listed, "pressedBy", SignInHelper.EMAIL));
  }

  private static Response see(String session, Practice practice, UUID entry) {
    return getIn(session, path(practice, "entries/" + entry));
  }

  private static Response waiting(String session, Practice practice) {
    return getIn(session, path(practice, "calls/waiting"));
  }

  private List<String> addresses() {
    return helper.asAdministrator(
        "SELECT entry_id || ' ' || address FROM transfers.directory_address ORDER BY 1");
  }

  private List<String> calls() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', state, address, called_by, decided_by, decided_by_platform)
        FROM transfers.directory_call ORDER BY called_at, ctid\
        """);
  }

  private List<String> history() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_id, subject_id, details, practice_id) FROM core.history
        WHERE type LIKE 'SHARED%' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """);
  }

  private String historyOf(String event, UUID person, UUID entry) {
    return historyOf(both.one(), event, person, entry);
  }

  private static String historyOf(Practice practice, String event, UUID person, UUID entry) {
    return "%s %s %s {} %s".formatted(event, person, entry, practice.id());
  }

  /** As it can be in the database, whatever the application does. */
  private void insertCall(Practice practice, UUID entry, String email, Person by, String state) {
    var isDropped = state.equals("NOT_LISTED");
    helper.asAdministrator(
        """
        INSERT INTO transfers.directory_call (id, entry_id, form_id, phone, listing, address,
          called_by, called_at, needs_second, state, ended_at, decided_by, practice_id)
        VALUES (gen_random_uuid(), '%s', gen_random_uuid(), '0255501001', 'https://listing.example',
          '%s', '%s', now(), %s, '%s', %s, %s, '%s')\
        """
            .formatted(
                entry,
                email,
                by.id(),
                isDropped || state.equals("WAITING"),
                state,
                state.equals("WAITING") ? "NULL" : "now()",
                isDropped ? "'%s'".formatted(staff.id()) : "NULL",
                practice.id()));
  }

  /** With the rights of the application, in a transaction of the practice. */
  private void asApplication(Practice practice, String sql) {
    transactions.run(
        PracticeScope.of(practice.id()),
        connection -> {
          try (var statement = connection.createStatement()) {
            return statement.executeUpdate(sql);
          }
        });
  }

  private void addAddress(Practice practice, UUID entry, String email) {
    asApplication(
        practice,
        "INSERT INTO transfers.directory_address VALUES ('%s', '%s')".formatted(entry, email));
  }

  private void assertAddressRefused() {
    assertThatThrownBy(() -> addAddress(both.one(), own, ADDRESS))
        .hasStackTraceContaining("An address needs a confirmed call of this practice");
    assertThat(addresses()).isEmpty();
  }

  /** Whatever the application does, no address is there without a call that stays. */
  @Test
  void theDatabaseTakesNoAddressWithoutACallOfThePractice() {
    assertAddressRefused();
    insertCall(both.one(), own, ADDRESS, admin, "WAITING");
    assertAddressRefused();
    insertCall(both.one(), own, ADDRESS, admin, "OVERTAKEN");
    insertCall(both.one(), own, OTHER_ADDRESS, staff, "CONFIRMED");
    insertCall(both.one(), theirs, ADDRESS, staff, "CONFIRMED");
    insertCall(both.other(), own, ADDRESS, otherStaff, "CONFIRMED");
    assertAddressRefused();

    insertCall(both.one(), own, ADDRESS, staff, "CONFIRMED");
    helper.asAdministrator(TwoPractices.MARKED);
    assertAddressRefused();
    helper.asAdministrator(TwoPractices.UNMARKED);
    addAddress(both.one(), own, ADDRESS);
    assertThat(addresses()).containsExactly(own + " " + ADDRESS);
  }

  @ParameterizedTest
  @ValueSource(strings = {"CONFIRMED", "NOT_LISTED", "OVERTAKEN"})
  void theDatabaseKeepsWhatBecameOfACall(String state) {
    insertCall(both.one(), own, ADDRESS, admin, state);
    var before = calls();
    for (var change :
        List.of(
            "state = 'OVERTAKEN', decided_by = NULL",
            "ended_at = now() + interval '1 day'",
            "state = 'WAITING', ended_at = NULL, decided_by = NULL",
            "decided_by = '%s'".formatted(staff.id()))) {
      assertThatThrownBy(
              () -> asApplication(both.one(), "UPDATE transfers.directory_call SET " + change))
          .hasStackTraceContaining("What became of a call cannot change");
    }
    assertThat(calls()).isEqualTo(before);
  }

  private SendingAddress sendingAddress(Practice practice, UUID entry) {
    return transactions.run(
        PracticeScope.of(practice.id()),
        connection -> Addresses.of(connection, entry, clock.instant()));
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  private void assertNothingSaved() {
    assertThat(calls()).isEmpty();
    assertThat(addresses()).isEmpty();
    assertThat(history()).isEmpty();
  }

  /** CONFIRM: another practice, or somebody else of the same one, added the number. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aCallConfirmsTheAddressAtOnceForEveryPractice(boolean isAddedByColleague) {
    var entry = isAddedByColleague ? own : theirs;
    see(asStaff, both.one(), entry)
        .then()
        .statusCode(200)
        .body("address", equalTo("NOT_CONFIRMED"))
        .body("needsSecond", equalTo(false))
        .body("missingChecks", empty())
        .body("call", nullValue());

    staffCalls(entry, " Records@Old-Harbour.example ")
        .then()
        .statusCode(200)
        .body("address", equalTo("CONFIRMED"))
        .body("oldPractice.emailState", equalTo("CONFIRMED"))
        .body("oldPractice.email", equalTo(ADDRESS))
        .body("call.state", equalTo("CONFIRMED"))
        .body("call.listing", equalTo(LISTING))
        .body("call.calledBy", equalTo("Invented Person " + staff.id()))
        .body("call.calledAt", equalTo("2026-12-24T01:00:00Z"))
        .body("call.own", equalTo(true));

    assertThat(addresses()).containsExactly(entry + " " + ADDRESS);
    assertThat(calls()).containsExactly("CONFIRMED %s %s".formatted(ADDRESS, staff.id()));
    assertThat(
            helper.asAdministrator(
                "SELECT concat_ws(' ', practice_id, entry_id, phone, listing, called_at = ended_at)"
                    + " FROM transfers.directory_call"))
        .containsExactly(
            "%s %s %s %s t"
                .formatted(
                    both.one().id(),
                    entry,
                    isAddedByColleague ? "0255501001" : "0255501002",
                    LISTING));
    assertThat(history())
        .containsExactly(
            historyOf("SHARED_ENTRY_CALLED", staff.id(), entry),
            historyOf("SHARED_ENTRY_CONFIRMED", staff.id(), entry));
    assertThat(sendingAddress(both.other(), entry))
        .isEqualTo(new SendingAddress.Confirmed(ADDRESS));
    see(asOtherStaff, both.other(), entry)
        .then()
        .statusCode(200)
        .body("address", equalTo("CONFIRMED"))
        .body("oldPractice.email", equalTo(ADDRESS))
        .body("call", nullValue());
  }

  /** So that the page can show it before it can't be changed any more. */
  @Test
  void whatWouldBeSavedIsShownFirst() {
    var path = path(both.one(), "entries/%s/calls/check".formatted(theirs));
    postIn(asStaff, path, details(remember("Records@b\u00fccher.example")))
        .then()
        .statusCode(200)
        .body("email", equalTo("records@xn--bcher-kva.example"))
        .body("listing", equalTo(LISTING));
    var nowhere = path(both.one(), "entries/%s/calls/check".formatted(UUID.randomUUID()));
    assertRefused(postIn(asStaff, nowhere, details(ADDRESS)), 404, "not-found");
    assertNothingSaved();
  }

  /** OWN_NUMBER: it counts for nobody yet, and no other practice sees that it waits. */
  @Test
  void whoAddedTheNumberNeedsASecondPerson() {
    var before = see(asOtherStaff, both.other(), own).asString();
    see(asAdmin, both.one(), own).then().body("needsSecond", equalTo(true));
    var call = waitingCall();

    assertThat(addresses()).isEmpty();
    assertThat(calls()).containsExactly("WAITING %s %s".formatted(ADDRESS, admin.id()));
    assertThat(history()).containsExactly(historyOf("SHARED_ENTRY_CALLED", admin.id(), own));
    assertThat(sendingAddress(both.one(), own))
        .isEqualTo(SendingAddress.None.WAITS_FOR_SECOND_PERSON);
    assertThat(sendingAddress(both.other(), own)).isEqualTo(SendingAddress.None.NOT_CONFIRMED);
    assertThat(see(asOtherStaff, both.other(), own).asString()).isEqualTo(before);
    waiting(asOtherStaff, both.other()).then().statusCode(200).body("calls", empty());
    for (var session : List.of(asAdmin, asStaff)) {
      waiting(session, both.one())
          .then()
          .statusCode(200)
          .body("more", equalTo(false))
          .body("calls.id", contains(call))
          .body("calls.own", contains(session.equals(asAdmin)))
          .body("calls.email", contains(ADDRESS))
          .body("calls.oldPractice.emailState", contains("NOT_CONFIRMED"));
    }
  }

  /** SECOND_PERSON: both are recorded. */
  @Test
  void aSecondPersonConfirmsWhatTheFirstOneWasGiven() {
    var call = waitingCall();
    clock.forward(Duration.ofMinutes(5));
    staffDecide(call, true)
        .then()
        .statusCode(200)
        .body("address", equalTo("CONFIRMED"))
        .body("call.state", equalTo("CONFIRMED"))
        .body("call.calledBy", equalTo("Invented Person " + admin.id()))
        .body("call.decidedBy", equalTo("Invented Person " + staff.id()))
        .body("call.decidedBySuperAdmin", equalTo(false))
        .body("call.endedAt", equalTo("2026-12-24T01:05:00Z"));
    assertThat(addresses()).containsExactly(own + " " + ADDRESS);
    assertThat(calls())
        .containsExactly("CONFIRMED %s %s %s".formatted(ADDRESS, admin.id(), staff.id()));
    assertThat(history())
        .containsExactly(
            historyOf("SHARED_ENTRY_CALLED", admin.id(), own),
            historyOf("SHARED_ENTRY_CONFIRMED", staff.id(), own));
    waiting(asStaff, both.one()).then().body("calls", empty());
  }

  /** The Super Admin finds it across practices, sees which one it was, and decides once. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theSuperAdminCanBeTheSecondPerson(boolean listed) {
    var call = waitingCall();
    var session = helper.signedIn(helper.account());
    getIn(session, "/api/staff/directory/calls/waiting")
        .then()
        .statusCode(200)
        .body("more", equalTo(false))
        .body("calls.practice", contains(both.one().id().toString()))
        .body("calls.practiceName", contains(both.one().name()))
        .body("calls.call.id", contains(call))
        .body("calls.call.calledBy", contains("Invented Person " + admin.id()))
        .body("calls.call.own", contains(false));
    getIn(session, "/api/staff/directory/calls").then().statusCode(200).body("calls", empty());

    for (var time = 0; time < 2; time++) {
      superAdminDecides(session, both.one(), call, listed)
          .then()
          .statusCode(200)
          .body("state", equalTo(listed ? "CONFIRMED" : "NOT_LISTED"))
          .body("decidedBySuperAdmin", equalTo(true))
          .body("decidedBy", nullValue());
    }
    assertRefused(superAdminDecides(session, both.one(), call, !listed), 409, "entry-call-decided");
    var superAdmin =
        UUID.fromString(
            helper
                .asAdministrator("SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'")
                .getFirst());
    assertThat(calls())
        .containsExactly(
            "%s %s %s %s"
                .formatted(listed ? "CONFIRMED" : "NOT_LISTED", ADDRESS, admin.id(), superAdmin));
    assertThat(addresses()).hasSize(listed ? 1 : 0);
    assertThat(history())
        .containsExactly(
            historyOf("SHARED_ENTRY_CALLED", admin.id(), own),
            historyOf(
                listed ? "SHARED_ENTRY_CONFIRMED" : "SHARED_ENTRY_NOT_LISTED", superAdmin, own));
    getIn(session, "/api/staff/directory/calls/waiting").then().body("calls", empty());
    getIn(session, "/api/staff/directory/calls").then().body("calls.call.id", contains(call));
    see(asAdmin, both.one(), own).then().body("call.decidedBySuperAdmin", equalTo(true));
  }

  private static final String ONLY_FILES_ACROSS =
      "INSERT INTO core.setting VALUES ('shared-entry.who-may-confirm', 2)";

  /** The setting says that no practice's word is enough, also when nobody added the number. */
  @Test
  void theSuperAdminCanKeepTheLastWord() {
    helper.asAdministrator(ONLY_FILES_ACROSS);
    see(asStaff, both.one(), theirs)
        .then()
        .body("onlyFilesAcross", equalTo(true))
        .body("needsSecond", equalTo(false));
    var answer = staffCalls(theirs, ADDRESS);
    answer.then().statusCode(200).body("address", equalTo("WAITS_FOR_SECOND_PERSON"));
    var call = answer.jsonPath().getString("call.id");
    waiting(asAdmin, both.one())
        .then()
        .body("onlyFilesAcross", equalTo(true))
        .body("calls.id", contains(call));

    // Neither answer counts, whoever gives it.
    for (var listed : List.of(true, false)) {
      assertRefused(decide(asAdmin, admin, call, listed), 409, "only-filesacross-confirms");
      assertRefused(staffDecide(call, listed), 409, "only-filesacross-confirms");
    }
    assertThat(calls()).containsExactly("WAITING %s %s".formatted(ADDRESS, staff.id()));
    assertThat(addresses()).isEmpty();
    assertThat(history()).containsExactly(historyOf("SHARED_ENTRY_CALLED", staff.id(), theirs));

    superAdminDecides(helper.signedIn(helper.account()), both.one(), call, true)
        .then()
        .statusCode(200)
        .body("state", equalTo("CONFIRMED"));
    assertThat(addresses()).containsExactly(theirs + " " + ADDRESS);
  }

  /** The answer was lost, and the Super Admin changed the setting before the next try. */
  @Test
  void whatWasDecidedBeforeStaysDecided() {
    var call = waitingCall();
    staffDecide(call, true).then().statusCode(200);
    helper.asAdministrator(ONLY_FILES_ACROSS);
    staffDecide(call, true).then().statusCode(200).body("address", equalTo("CONFIRMED"));
    assertRefused(staffDecide(call, false), 409, "entry-call-decided");
    assertRefused(staffDecide(UUID.randomUUID().toString(), true), 404, "not-found");
  }

  /** What waited because of it doesn't confirm itself when it is changed back. */
  @Test
  void aCallThatWaitsStaysWhenPracticesMayConfirmAgain() {
    helper.asAdministrator(ONLY_FILES_ACROSS);
    var call = staffCalls(theirs, ADDRESS).jsonPath().getString("call.id");
    helper.asAdministrator("DELETE FROM core.setting");
    assertThat(calls()).containsExactly("WAITING %s %s".formatted(ADDRESS, staff.id()));
    assertThat(addresses()).isEmpty();
    assertRefused(staffDecide(call, true), 409, "second-person-needed");
    decide(asAdmin, admin, call, true).then().statusCode(200).body("address", equalTo("CONFIRMED"));
  }

  /** Asked again after the wait. */
  @Test
  void theLastWordCanChangeWhileSomebodyWaits() throws Exception {
    var call = waitingCall();
    var decided =
        helper.whileOneWaits(
            lockOf(own),
            () -> staffDecide(call, true),
            () -> helper.asAdministrator(ONLY_FILES_ACROSS));
    assertRefused(decided, 409, "only-filesacross-confirms");
    assertThat(addresses()).isEmpty();
    helper.asAdministrator("DELETE FROM core.setting");
    var recorded =
        helper.whileOneWaits(
            lockOf(theirs),
            () -> staffCalls(theirs, OTHER_ADDRESS),
            () -> helper.asAdministrator(ONLY_FILES_ACROSS));
    recorded.then().statusCode(200).body("address", equalTo("WAITS_FOR_SECOND_PERSON"));
    assertThat(addresses()).isEmpty();
  }

  /** SAME_PERSON: in another window, with another role, and with either answer. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theFirstPersonIsNeverTheSecondOne(boolean listed) {
    var call = waitingCall();
    assertRefused(decide(asAdmin, admin, call, listed), 409, "second-person-needed");
    var otherWindow = practices.sessionOf(admin);
    assertRefused(decide(otherWindow, admin, call, listed), 409, "second-person-needed");
    helper.asAdministrator(
        "UPDATE core.person SET role = 'STAFF' WHERE id = '%s'".formatted(admin.id()));
    assertRefused(decide(asAdmin, admin, call, listed), 409, "second-person-needed");
    see(asAdmin, both.one(), own).then().body("call.own", equalTo(true));
    assertThat(calls()).containsExactly("WAITING %s %s".formatted(ADDRESS, admin.id()));
    assertThat(addresses()).isEmpty();

    // The database refuses it too, whatever the application does.
    assertThatThrownBy(() ->
            helper.asAdministrator(
                """
                UPDATE transfers.directory_call
                SET state = 'CONFIRMED', ended_at = called_at, decided_by = called_by\
                """))
        .hasMessageContaining("directory_call");
    assertThatThrownBy(() ->
            helper.asAdministrator(
                "UPDATE transfers.directory_call SET state = 'CONFIRMED', ended_at = called_at"))
        .hasMessageContaining("directory_call");
  }

  /** Whoever left and was invited again has another ID, and is the same person all the same. */
  @Test
  void whoCameBackIsStillTheSamePerson() {
    var call = waitingCall();
    remove(admin);
    var again = addPerson(admin.email(), ADMIN);
    var session = practices.sessionOf(again);
    assertRefused(decide(session, again, call, true), 409, "second-person-needed");
    waiting(session, both.one()).then().body("calls.own", contains(true));

    // The same for the number: it was added by this person.
    see(session, both.one(), own).then().body("needsSecond", equalTo(true));
    record(session, both.one(), own, form(again, ADDRESS))
        .then()
        .statusCode(200)
        .body("address", equalTo("WAITS_FOR_SECOND_PERSON"));
    assertThat(addresses()).isEmpty();
  }

  /** Whoever added the number in one practice isn't its second person in the next one either. */
  @Test
  void whoWentToAnotherPracticeIsStillTheSamePerson() {
    remove(admin);
    var there = addPerson(both.other(), admin.email(), STAFF);
    var session = practices.sessionOf(there);
    var seen = see(session, both.other(), own);
    seen.then().statusCode(200).body("needsSecond", equalTo(true)).body("typedEmail", nullValue());
    var answer = record(session, both.other(), own, form(there, ADDRESS));
    answer.then().statusCode(200).body("address", equalTo("WAITS_FOR_SECOND_PERSON"));
    for (var text : List.of(seen.asString(), answer.asString())) {
      assertThat(text)
          .doesNotContain(both.one().id().toString(), both.one().name(), admin.id().toString());
    }
    assertThat(addresses()).isEmpty();
    assertThat(history())
        .containsExactly(historyOf(both.other(), "SHARED_ENTRY_CALLED", there.id(), own));

    // For everybody else there it is as before, and a question about another practice says no.
    see(asOtherStaff, both.other(), own).then().body("needsSecond", equalTo(false));
    assertThat(wasAddedBy(both.other(), there)).isTrue();
    assertThat(wasAddedBy(both.other(), otherStaff)).isFalse();
    assertThat(wasAddedBy(both.other(), admin)).isFalse();
    assertThat(wasAddedBy(both.one(), there)).isFalse();
    othersCall(own, ADDRESS).then().statusCode(200).body("address", equalTo("CONFIRMED"));
  }

  private boolean wasAddedBy(Practice asking, Person person) {
    return transactions.run(
        PracticeScope.of(asking.id()),
        connection -> {
          try (var statement = connection.createStatement();
              var answer =
                  statement.executeQuery(
                      "SELECT transfers.was_added_by('%s', '%s')".formatted(own, person.id()))) {
            return answer.next() && answer.getBoolean(1);
          }
        });
  }

  /** LEFT */
  @Test
  void somebodyElseDecidesAlsoAfterTheFirstPersonLeft() {
    var call = waitingCall();
    remove(admin);
    waiting(asStaff, both.one())
        .then()
        .body("calls.calledBy", contains("Invented Person " + admin.id()));
    staffDecide(call, true).then().statusCode(200).body("address", equalTo("CONFIRMED"));
  }

  private void remove(Person person) {
    helper.asAdministrator(
        "DELETE FROM core.session WHERE person_id = '%s'".formatted(person.id()));
    helper.asAdministrator(
        "UPDATE core.person SET removed_at = now() WHERE id = '%s'".formatted(person.id()));
  }

  private Person addPerson(String email, String role) {
    return addPerson(both.one(), email, role);
  }

  private Person addPerson(Practice practice, String email, String role) {
    var id = UUID.randomUUID();
    helper.asAdministrator(
        """
        INSERT INTO core.person (id, name, email, role, created_at, practice_id)
        VALUES ('%s', 'Invented Person %s', '%s', '%s', now(), '%s')\
        """
            .formatted(id, remember("" + id), email, role, practice.id()));
    return new Person(id, email, null);
  }

  /** NOT_LISTED: the address is dropped, and somebody can call again. */
  @Test
  void anAddressWhoseNumberIsNotListedIsDropped() {
    var call = waitingCall();
    for (var time = 0; time < 2; time++) {
      staffDecide(call, false)
          .then()
          .statusCode(200)
          .body("address", equalTo("NOT_CONFIRMED"))
          .body("call.state", equalTo("NOT_LISTED"));
    }
    assertThat(addresses()).isEmpty();
    assertThat(calls())
        .containsExactly("NOT_LISTED %s %s %s".formatted(ADDRESS, admin.id(), staff.id()));
    assertThat(history())
        .containsExactly(
            historyOf("SHARED_ENTRY_CALLED", admin.id(), own),
            historyOf("SHARED_ENTRY_NOT_LISTED", staff.id(), own));
    assertRefused(staffDecide(call, true), 409, "entry-call-decided");
    waiting(asStaff, both.one()).then().body("calls", empty());
    staffCalls(own, ADDRESS).then().statusCode(200).body("address", equalTo("CONFIRMED"));
  }

  /** Whoever comes second learns that it is decided, and changes nothing. */
  @Test
  void twoSecondPeopleAtTheSameMomentDontBothDecide() throws Exception {
    var third = addPerson(remember("third." + UUID.randomUUID() + "@clinic.example"), STAFF);
    var asThird = practices.sessionOf(third);
    var call = waitingCall();
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.practice WHERE id = '%s' FOR UPDATE".formatted(both.one().id()),
            () -> staffDecide(call, false),
            () -> decide(asThird, third, call, true));
    answers.getFirst().get().then().statusCode(200);
    assertRefused(answers.getLast().get(), 409, "entry-call-decided");
    assertThat(addresses()).isEmpty();
  }

  /** NOT_CHECKED: the gate says no before anything typed is looked at. */
  @Test
  void aPracticeThatIsNotCheckedConfirmsNothing() {
    helper.asAdministrator(
        "UPDATE core.practice SET phone = '0255501177' WHERE id = '%s'".formatted(both.one().id()));
    assertRefused(staffCalls(theirs, ADDRESS), 403, "practice-not-checked");
    assertRefused(
        postIn(
            asStaff,
            path(both.one(), "entries/%s/calls/check".formatted(theirs)),
            details(ADDRESS)),
        403,
        "practice-not-checked");
    see(asStaff, both.one(), theirs)
        .then()
        .statusCode(200)
        .body("missingChecks", contains("ABN", "LISTING", "CALL"));
    assertNothingSaved();
  }

  /** The form was open, and even sent, when a detail of the practice changed. */
  @Test
  void aCheckThatEndsMeanwhileIsNoticed() throws Exception {
    var answer =
        helper.whileItChanges(
            "UPDATE core.practice SET phone = '0255501177' WHERE id = '%s'"
                .formatted(both.one().id()),
            () -> staffCalls(theirs, ADDRESS));
    assertRefused(answer, 403, "practice-not-checked");
    assertNothingSaved();
  }

  /** Nobody can confirm what an unchecked practice was told, but everybody can drop it. */
  @Test
  void theSecondPersonNeedsACheckedPracticeToo() throws Exception {
    var call = waitingCall();
    var session = helper.signedIn(helper.account());
    var answer =
        helper.whileItChanges(
            "UPDATE core.practice SET phone = '0255501177' WHERE id = '%s'"
                .formatted(both.one().id()),
            () -> staffDecide(call, true));
    assertRefused(answer, 403, "practice-not-checked");
    assertRefused(superAdminDecides(session, both.one(), call, true), 403, "practice-not-checked");
    assertThat(calls()).containsExactly("WAITING %s %s".formatted(ADDRESS, admin.id()));
    assertThat(addresses()).isEmpty();
    staffDecide(call, false).then().statusCode(200);
  }

  /** MISSING: everything together, and nothing is saved. */
  @Test
  void everythingMissingIsNamedTogether() {
    var all = contains("CALL_MISSING", "LISTING_WRONG", "EMAIL_WRONG");
    var form = form(staff, ADDRESS);
    for (var details :
        List.of(
            Map.<String, Object>of(),
            Map.<String, Object>of(
                "called", false, "listing", "harbour.example", "email", "records"))) {
      form.put("details", details);
      record(asStaff, both.one(), theirs, form)
          .then()
          .statusCode(422)
          .body("code", equalTo("entry-call-wrong"))
          .body("wrong", all);
      postIn(asStaff, path(both.one(), "entries/%s/calls/check".formatted(theirs)), details)
          .then()
          .statusCode(422)
          .body("wrong", all);
    }
    assertNothingSaved();
  }

  @ParameterizedTest
  @CsvSource({
    "called, false, CALL_MISSING",
    "listing, http://listing.example/harbour, LISTING_WRONG",
    "listing, https://10.0.0.1/, LISTING_WRONG",
    "listing, ' ', LISTING_WRONG",
    "email, records@, EMAIL_WRONG",
    "email, '', EMAIL_WRONG",
    "email, r\u0435cords@old harbour.example, EMAIL_WRONG"
  })
  void eachPartIsNeeded(String field, String value, String wrong) {
    var details = details(ADDRESS);
    details.put(field, field.equals("called") ? (Object) Boolean.valueOf(value) : value);
    var form = form(staff, ADDRESS);
    form.put("details", details);
    record(asStaff, both.one(), theirs, form).then().statusCode(422).body("wrong", contains(wrong));
    assertNothingSaved();
  }

  private static String lockOf(UUID entry) {
    return "SELECT pg_advisory_xact_lock(hashtextextended('filesacross directory entry %s', 0))"
        .formatted(entry);
  }

  /** TWO_AT_ONCE: one wins, and the other one hears that there is an address, not whose. */
  @Test
  void twoPracticesAtTheSameMomentConfirmOneAddress() throws Exception {
    var answers =
        helper.whileLocked(
            lockOf(theirs),
            () -> staffCalls(theirs, ADDRESS),
            () -> othersCall(theirs, OTHER_ADDRESS));
    answers.getFirst().get().then().statusCode(200).body("call.state", equalTo("CONFIRMED"));
    var second = answers.getLast().get();
    second
        .then()
        .statusCode(200)
        .body("address", equalTo("CONFIRMED"))
        .body("oldPractice.email", equalTo(ADDRESS))
        .body("call.state", equalTo("OVERTAKEN"))
        .body("call.email", equalTo(OTHER_ADDRESS));
    assertNothingOfTheFirstPractice(second.asString());
    assertThat(addresses()).containsExactly(theirs + " " + ADDRESS);
    assertThat(calls())
        .containsExactlyInAnyOrder(
            "CONFIRMED %s %s".formatted(ADDRESS, staff.id()),
            "OVERTAKEN %s %s".formatted(OTHER_ADDRESS, otherStaff.id()));

    assertThat(history())
        .containsExactlyInAnyOrder(
            historyOf("SHARED_ENTRY_CALLED", staff.id(), theirs),
            historyOf("SHARED_ENTRY_CONFIRMED", staff.id(), theirs),
            historyOf(both.other(), "SHARED_ENTRY_CALLED", otherStaff.id(), theirs),
            historyOf(both.other(), "SHARED_ENTRY_CALL_OVERTAKEN", otherStaff.id(), theirs));

    // The database itself takes no second one.
    assertThatThrownBy(() ->
            helper.asAdministrator(
                "INSERT INTO transfers.directory_address VALUES ('%s', 'second@old.example')"
                    .formatted(theirs)))
        .cause()
        .isInstanceOfSatisfying(
            SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("23505"));
  }

  /** Each hears what became of their own call, and later the confirmed one is shown. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void twoPeopleOfOnePracticeHearAboutTheirOwnCall(boolean isAtOnce) throws Exception {
    var first = form(admin, ADDRESS);
    var second = form(staff, OTHER_ADDRESS);
    Response firstAnswer;
    Response secondAnswer;
    if (isAtOnce) {
      var answers =
          helper.whileLocked(
              lockOf(theirs),
              () -> record(asAdmin, both.one(), theirs, first),
              () -> record(asStaff, both.one(), theirs, second));
      firstAnswer = answers.getFirst().get();
      secondAnswer = answers.getLast().get();
    } else {
      firstAnswer = record(asAdmin, both.one(), theirs, first);
      clock.forward(Duration.ofMinutes(1));
      secondAnswer = record(asStaff, both.one(), theirs, second);
    }
    assertCall(firstAnswer, "CONFIRMED", ADDRESS, true);
    // Also when the same form is sent again.
    for (var answer : List.of(secondAnswer, record(asStaff, both.one(), theirs, second))) {
      assertCall(answer, "OVERTAKEN", OTHER_ADDRESS, true);
      answer
          .then()
          .body("address", equalTo("CONFIRMED"))
          .body("oldPractice.email", equalTo(ADDRESS));
    }
    assertCall(record(asAdmin, both.one(), theirs, first), "CONFIRMED", ADDRESS, true);
    assertCall(see(asStaff, both.one(), theirs), "CONFIRMED", ADDRESS, false);
    assertThat(addresses()).containsExactly(theirs + " " + ADDRESS);
  }

  private static void assertCall(Response answer, String state, String email, boolean isOwn) {
    answer
        .then()
        .statusCode(200)
        .body("call.state", equalTo(state))
        .body("call.email", equalTo(email))
        .body("call.own", equalTo(isOwn));
  }

  /** A decision that is sent again is answered about its call, not about a later one. */
  @Test
  void aDecisionIsAnsweredAboutItsCall() {
    var call = waitingCall();
    staffDecide(call, false).then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    staffCalls(own, OTHER_ADDRESS).then().statusCode(200).body("address", equalTo("CONFIRMED"));
    staffDecide(call, false)
        .then()
        .statusCode(200)
        .body("call.id", equalTo(call))
        .body("call.state", equalTo("NOT_LISTED"))
        .body("address", equalTo("CONFIRMED"));
    assertCall(see(asStaff, both.one(), own), "CONFIRMED", OTHER_ADDRESS, true);
  }

  /** While one is confirmed, everybody still sees the entry as it was, and never two addresses. */
  @Test
  void whoReadsMeanwhileSeesNoneOrOne() throws SQLException {
    helper.whileHeld(
        "INSERT INTO transfers.directory_address VALUES ('%s', '%s')".formatted(theirs, ADDRESS),
        () -> {
          see(asOtherStaff, both.other(), theirs)
              .then()
              .statusCode(200)
              .body("address", equalTo("NOT_CONFIRMED"));
          assertThat(sendingAddress(both.one(), theirs))
              .isEqualTo(SendingAddress.None.NOT_CONFIRMED);
        });
  }

  /** What waited in one practice is over as soon as another one confirmed an address. */
  @Test
  void aWaitingCallIsOvertakenByAnotherPractice() {
    var call = waitingCall();
    othersCall(own, OTHER_ADDRESS).then().statusCode(200).body("address", equalTo("CONFIRMED"));

    var session = helper.signedIn(helper.account());
    getIn(session, "/api/staff/directory/calls/waiting").then().body("calls", empty());
    getIn(session, "/api/staff/directory/calls")
        .then()
        .body("calls.call.find { it.id == '%s' }.state".formatted(call), equalTo("OVERTAKEN"))
        .body("calls", hasSize(2));
    waiting(asStaff, both.one()).then().body("calls", empty());
    var seen = see(asStaff, both.one(), own);
    seen.then()
        .body("address", equalTo("CONFIRMED"))
        .body("oldPractice.email", equalTo(OTHER_ADDRESS))
        .body("call.state", equalTo("OVERTAKEN"))
        .body("call.endedAt", nullValue());
    assertThat(seen.asString()).doesNotContain(both.other().id().toString(), otherStaff.email());

    // Whoever still had the page open changes nothing with a yes.
    staffDecide(call, true).then().statusCode(200).body("call.state", equalTo("OVERTAKEN"));
    assertThat(addresses()).containsExactly(own + " " + OTHER_ADDRESS);
    assertThat(history())
        .contains(historyOf("SHARED_ENTRY_CALL_OVERTAKEN", staff.id(), own))
        .doesNotContain(historyOf("SHARED_ENTRY_CONFIRMED", staff.id(), own));
  }

  /** So a wrong letter in the address isn't the end. The rule about two people stays. */
  @Test
  void anotherCallTakesThePlaceOfOneThatWaits() {
    var first = waitingCall();
    clock.forward(Duration.ofMinutes(1));
    adminCalls(own, OTHER_ADDRESS).then().body("address", equalTo("WAITS_FOR_SECOND_PERSON"));
    assertRefused(staffDecide(first, true), 409, "entry-call-decided");
    waiting(asStaff, both.one()).then().body("calls.email", contains(OTHER_ADDRESS));

    clock.forward(Duration.ofMinutes(1));
    staffCalls(own, ADDRESS).then().statusCode(200).body("address", equalTo("CONFIRMED"));
    assertThat(calls())
        .containsExactly(
            "OVERTAKEN %s %s".formatted(ADDRESS, admin.id()),
            "OVERTAKEN %s %s".formatted(OTHER_ADDRESS, admin.id()),
            "CONFIRMED %s %s".formatted(ADDRESS, staff.id()));
    assertThat(history())
        .containsExactly(
            historyOf("SHARED_ENTRY_CALLED", admin.id(), own),
            historyOf("SHARED_ENTRY_CALL_OVERTAKEN", admin.id(), own),
            historyOf("SHARED_ENTRY_CALLED", admin.id(), own),
            historyOf("SHARED_ENTRY_CALL_OVERTAKEN", staff.id(), own),
            historyOf("SHARED_ENTRY_CALLED", staff.id(), own),
            historyOf("SHARED_ENTRY_CONFIRMED", staff.id(), own));
  }

  /** It can only be dropped, also for a practice that couldn't confirm anything now. */
  @ParameterizedTest
  @CsvSource({"true, practice-suspended", "false, product-off"})
  void theSuperAdminConfirmsNothingForAPracticeThatIsStopped(boolean isSuspended, String code) {
    var call = waitingCall();
    if (isSuspended) {
      practices.suspend(both.one());
    } else {
      practices.switchOff(both.one());
    }
    var before = history();
    var session = helper.signedIn(helper.account());
    assertRefused(superAdminDecides(session, both.one(), call, true), 403, code);
    assertThat(calls()).containsExactly("WAITING %s %s".formatted(ADDRESS, admin.id()));
    assertThat(addresses()).isEmpty();
    assertThat(history()).isEqualTo(before);
    superAdminDecides(session, both.one(), call, false)
        .then()
        .statusCode(200)
        .body("state", equalTo("NOT_LISTED"));
  }

  /** Nobody of the practice decides about new work, and that is asked for a yes and for a no. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void withoutTheProductNobodyDecidesAFirstCall(boolean listed) {
    var call = waitingCall();
    practices.switchOff(both.one());
    var before = history();
    assertRefused(staffDecide(call, listed), 403, "product-off");
    assertThat(calls()).containsExactly("WAITING %s %s".formatted(ADDRESS, admin.id()));
    assertThat(addresses()).isEmpty();
    assertThat(history()).isEqualTo(before);
  }

  /** The day of the call where the practice is, and not of the decision about it. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theDayOfTheCallIsKept(boolean needsSecond) {
    // In Sydney it is the next day already.
    clock.stopAt(Instant.parse("2026-12-24T13:30:00Z"));
    asAdmin = practices.sessionOf(admin);
    asStaff = practices.sessionOf(staff);
    if (needsSecond) {
      var call = waitingCall();
      clock.forward(Duration.ofDays(1));
      asStaff = practices.sessionOf(staff);
      staffDecide(call, true).then().statusCode(200);
    } else {
      staffCalls(theirs, ADDRESS).then().statusCode(200);
    }
    assertThat(helper.asAdministrator("SELECT confirmed_on::text FROM transfers.directory_address"))
        .containsExactly("2026-12-25");
  }

  /** The oldest first, and the last one can be reached. */
  @Test
  void whatWaitsIsListedPageByPage() {
    helper.asAdministrator(
        """
        WITH entry AS (
          INSERT INTO transfers.directory_entry
            (id, name, suburb, state, phone, listing, needs_approval)
          SELECT gen_random_uuid(), 'Invented Many ' || n, 'Invented Town', 'NSW',
            '02555' || 20000 + n, 'https://listing.example', false
          FROM generate_series(1, 51) n RETURNING id, phone)
        INSERT INTO transfers.directory_call (id, entry_id, form_id, phone, listing, address,
          called_by, called_at, needs_second, state, practice_id)
        SELECT gen_random_uuid(), id, gen_random_uuid(), phone, 'https://listing.example',
          'many@old.example', '%s', now() - right(phone, 2)::integer * interval '1 minute', true,
          'WAITING', '%s'
        FROM entry\
        """
            .formatted(admin.id(), both.one().id()));
    var expected =
        helper.asAdministrator("SELECT id::text FROM transfers.directory_call ORDER BY called_at");
    var ofPractice = path(both.one(), "calls/waiting");
    assertPages(asStaff, ofPractice, "calls.id", expected);
    var session = helper.signedIn(helper.account());
    assertPages(session, "/api/staff/directory/calls/waiting", "calls.call.id", expected);
  }

  private static void assertPages(String session, String path, String ids, List<String> expected) {
    var first = getIn(session, path);
    first.then().statusCode(200).body("more", equalTo(true));
    assertThat(first.jsonPath().getList(ids, String.class)).isEqualTo(expected.subList(0, 50));
    var second = getIn(session, path + "?before=" + expected.get(49));
    second.then().statusCode(200).body("more", equalTo(false));
    assertThat(second.jsonPath().getList(ids, String.class)).isEqualTo(expected.subList(50, 51));
  }

  /** DUPLICATE_WAITS, also when somebody marked it after the call. */
  @Test
  void aPossibleDuplicateWaitsForFilesAcross() {
    var call = waitingCall();
    var session = helper.signedIn(helper.account());
    waiting(asStaff, both.one()).then().body("calls.possibleDuplicate", contains(false));
    helper.asAdministrator(TwoPractices.MARKED);
    waiting(asStaff, both.one()).then().body("calls.possibleDuplicate", contains(true));
    see(asStaff, both.one(), own).then().body("call.possibleDuplicate", equalTo(true));
    getIn(session, "/api/staff/directory/calls/waiting")
        .then()
        .body("calls.call.possibleDuplicate", contains(true));
    see(asStaff, both.one(), theirs)
        .then()
        .statusCode(200)
        .body("address", equalTo("POSSIBLE_DUPLICATE"));
    assertRefused(staffCalls(theirs, ADDRESS), 409, "entry-doubtful");
    assertRefused(
        postIn(
            asStaff,
            path(both.one(), "entries/%s/calls/check".formatted(theirs)),
            details(ADDRESS)),
        409,
        "entry-doubtful");
    assertRefused(staffDecide(call, true), 409, "entry-doubtful");
    assertRefused(superAdminDecides(session, both.one(), call, true), 409, "entry-doubtful");
    assertThat(sendingAddress(both.one(), own)).isEqualTo(SendingAddress.None.POSSIBLE_DUPLICATE);
    assertThat(addresses()).isEmpty();
    assertThat(calls()).hasSize(1);
    staffDecide(call, false).then().statusCode(200).body("call.state", equalTo("NOT_LISTED"));
  }

  /** DUPLICATE_WAITS, when it is marked at the very moment of the call or of the decision. */
  @Test
  void aPossibleDuplicateIsNoticedInTheLastMoment() throws Exception {
    var call = waitingCall();
    assertRefused(
        helper.whileItChanges(markedWhileLocked(theirs), () -> staffCalls(theirs, ADDRESS)),
        409,
        "entry-doubtful");
    assertRefused(
        helper.whileItChanges(markedWhileLocked(own), () -> staffDecide(call, true)),
        409,
        "entry-doubtful");
    assertThat(addresses()).isEmpty();
    assertThat(calls()).containsExactly("WAITING %s %s".formatted(ADDRESS, admin.id()));
  }

  private static String markedWhileLocked(UUID entry) {
    return """
    DO $$ BEGIN
      PERFORM pg_advisory_xact_lock(hashtextextended('filesacross directory entry %s', 0));
      PERFORM set_config('session_replication_role', 'replica', true);
      UPDATE transfers.directory_entry SET needs_approval = true WHERE id = '%s';
    END $$\
    """
        .formatted(entry, entry);
  }

  /**
   * OTHER_PRACTICE: every answer to the other practice that has an entry in it is the same, to the
   * last letter, whether anything about the confirmation is there or not.
   */
  @Test
  void nobodyElseLearnsWhoConfirmedIt() {
    clock.forward(Duration.ofMinutes(3));
    var call = waitingCall();
    staffDecide(call, true).then().statusCode(200);
    clock.forward(Duration.ofMinutes(7));
    var form = UUID.randomUUID();
    var answers = answersToTheOtherPractice(form);
    answers.forEach((what, answer) -> {
      assertThat(answer).as(what).contains(own.toString(), "\"CONFIRMED\"", ADDRESS);
      assertNothingOfTheFirstPractice(answer);
      assertThat(answer).as(what).doesNotContain(call, LISTING, "2026-12-24T01:03");
    });

    helper.asAdministrator("TRUNCATE transfers.directory_call");
    helper.asAdministrator(
        "DELETE FROM core.history WHERE practice_id = '%s'".formatted(both.one().id()));
    assertThat(answersToTheOtherPractice(form)).isEqualTo(answers);
    staffCalls(own, OTHER_ADDRESS).then().statusCode(200).body("call.state", equalTo("OVERTAKEN"));

    // And the database itself lists nothing to anybody but the platform.
    boolean isAnyFound =
        transactions.run(
            PracticeScope.of(both.other().id()),
            connection -> {
              try (var statement = connection.createStatement();
                  var found =
                      statement.executeQuery(
                          "SELECT * FROM transfers.list_directory_calls(false, NULL, 9)")) {
                return found.next();
              }
            });
    assertThat(isAnyFound).isFalse();
  }

  private Map<String, String> answersToTheOtherPractice(UUID form) {
    var practice = both.other();
    var answers = new HashMap<String, String>();
    var name = "Shared Invention " + own;
    answers.put(
        "search",
        postIn(asOtherStaff, path(practice, "search"), Map.of("text", "0255501001")).asString());
    var similar =
        Map.of(
            "name", name,
            "suburb", "Invented Town",
            "state", "NSW",
            "phone", "0255501001",
            "listing", "https://listing.example/typed-by-the-other-practice");
    answers.put(
        "check of a similar one",
        postIn(asOtherStaff, path(practice, "entries/check"), similar).asString());
    answers.put(
        "adding a similar one",
        postIn(
                asOtherStaff,
                path(practice, "entries"),
                Map.of(
                    "form",
                    form,
                    "typedBy",
                    otherStaff.email(),
                    "details",
                    similar,
                    "shown",
                    List.of()))
            .asString());
    answers.put("the entry", see(asOtherStaff, practice, own).asString());
    var base = "/api/staff/practices/%s".formatted(practice.id());
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        UPDATE transfers.request SET entry_id = '%s' WHERE id = '%s';
        SET session_replication_role = DEFAULT\
        """
            .formatted(own, practice.request()));
    var page = Map.of("page", form, "openedBy", otherStaff.email());
    answers.put(
        "a Request",
        postIn(asOtherStaff, base + "/requests/%s/open".formatted(practice.request()), page)
            .asString());
    answers.put(
        "its form",
        postIn(
                asOtherStaff,
                base + "/signing-packs/%s/open".formatted(practice.signingPack()),
                page)
            .asString());
    return answers;
  }

  private void assertNothingOfTheFirstPractice(String answer) {
    assertThat(answer)
        .doesNotContain(
            both.one().id().toString(),
            both.one().name(),
            admin.id().toString(),
            admin.email(),
            staff.id().toString(),
            staff.email());
  }

  /** What somebody typed with the entry is offered to that practice, and never to another one. */
  @Test
  void anAddressThatNobodyConfirmedStaysInItsPractice() {
    helper.asAdministrator(
        "UPDATE transfers.directory_addition SET unconfirmed_email = '%s' WHERE entry_id = '%s'"
            .formatted(OTHER_ADDRESS, own));
    see(asStaff, both.one(), own)
        .then()
        .body("typedEmail", equalTo(OTHER_ADDRESS))
        .body("oldPractice.email", nullValue())
        .body("address", equalTo("NOT_CONFIRMED"));
    var other = see(asOtherStaff, both.other(), own);
    other.then().statusCode(200).body("typedEmail", nullValue());
    assertThat(other.asString()).doesNotContain(OTHER_ADDRESS);
  }

  /** After a lost answer, and at the same moment in two windows. */
  @Test
  void theSameFormRecordsOneCall() throws Exception {
    var form = form(staff, ADDRESS);
    var answers =
        helper.whileLocked(
            lockOf(theirs),
            () -> record(asStaff, both.one(), theirs, form),
            () -> record(asStaff, both.one(), theirs, form));
    for (var answer : answers) {
      answer.get().then().statusCode(200).body("call.state", equalTo("CONFIRMED"));
    }
    assertThat(calls()).hasSize(1);
    assertThat(history()).hasSize(2);

    var changed = new HashMap<>(form);
    changed.put("details", details(OTHER_ADDRESS));
    assertRefused(record(asStaff, both.one(), theirs, changed), 409, "form-used");
    assertRefused(record(asStaff, both.one(), own, form), 409, "form-used");
    // The ID of a form says nothing to another practice.
    changed.put("typedBy", otherStaff.email());
    record(asOtherStaff, both.other(), own, changed).then().statusCode(200);
  }

  /** An old page of somebody else in the same browser, and what isn't there. */
  @Test
  void whatSomebodyElseTypedOrNamesNothingIsRefused() {
    var form = form(staff, ADDRESS);
    form.put("typedBy", admin.email());
    assertRefused(record(asStaff, both.one(), theirs, form), 404, "not-found");
    for (var part : List.of("form", "typedBy", "details")) {
      var without = form(staff, ADDRESS);
      without.put(part, null);
      assertRefused(record(asStaff, both.one(), theirs, without), 400, "bad-request");
    }
    assertRefused(staffCalls(UUID.randomUUID(), ADDRESS), 404, "not-found");
    assertRefused(see(asStaff, both.one(), UUID.randomUUID()), 404, "not-found");
    assertNothingSaved();

    var call = waitingCall();
    assertRefused(decide(asStaff, admin, call, true), 404, "not-found");
    assertRefused(staffDecide(UUID.randomUUID().toString(), true), 404, "not-found");
    postIn(
            asStaff,
            path(both.one(), "calls/%s/decide".formatted(call)),
            Map.of("pressedBy", staff.email()))
        .then()
        .statusCode(400);
    // A call of the other practice, from the own one.
    var other = path(both.other(), "calls/%s/decide".formatted(call));
    assertRefused(
        postIn(asOtherStaff, other, Map.of("listed", true, "pressedBy", otherStaff.email())),
        404,
        "not-found");
    var session = helper.signedIn(helper.account());
    assertRefused(superAdminDecides(session, both.other(), call, true), 404, "not-found");
    assertThat(calls()).containsExactly("WAITING %s %s".formatted(ADDRESS, admin.id()));
  }

  /** What was sent before still gets its answer. */
  @Test
  void aPracticeRecordsOnlySoManyCallsInADay() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('shared-entry-call.per-day', 10)");
    var first = form(admin, ADDRESS);
    record(asAdmin, both.one(), own, first).then().statusCode(200);
    clock.forward(Duration.ofHours(1));
    for (var number = 1; number < 10; number++) {
      adminCalls(own, ADDRESS).then().statusCode(200);
    }
    staffCalls(own, ADDRESS)
        .then()
        .statusCode(429)
        .body("code", equalTo("entry-call-limit"))
        .body("nextAt", equalTo("2026-12-25T01:00:00Z"));
    assertThat(calls()).hasSize(10);
    assertThat(addresses()).isEmpty();
    record(asAdmin, both.one(), own, first).then().statusCode(200);
    othersCall(theirs, ADDRESS).then().statusCode(200);

    clock.stopAt(SignInHelper.START.plus(Duration.ofDays(1)));
    asStaff = practices.sessionOf(staff);
    staffCalls(own, ADDRESS).then().statusCode(200);
  }

  /** Whoever waits for something of the own practice doesn't hold the entry yet. */
  @Test
  void aPracticeThatWaitsHoldsUpNoOther() throws Exception {
    var answer =
        helper.whileOneWaits(
            "SELECT 1 FROM core.person WHERE id = '%s' FOR UPDATE".formatted(staff.id()),
            () -> staffCalls(theirs, ADDRESS),
            () -> othersCall(own, OTHER_ADDRESS).then().statusCode(200));
    answer.then().statusCode(200);
  }

  @Test
  void whoWaitsTooLongIsAskedToTryAgain() throws Exception {
    var form = form(staff, ADDRESS);
    helper.whileHeld(
        lockOf(theirs),
        () ->
            assertRefused(
                record(asStaff, both.one(), theirs, form), 503, "temporarily-unavailable"));
    assertNothingSaved();
    record(asStaff, both.one(), theirs, form).then().statusCode(200);
  }

  /** The Super Admin sees who confirmed what in which practice, page by page. */
  @Test
  void theSuperAdminSeesEveryCall() {
    staffCalls(theirs, ADDRESS).then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    othersCall(own, OTHER_ADDRESS).then().statusCode(200);
    var session = helper.signedIn(helper.account());
    var all = getIn(session, "/api/staff/directory/calls");
    all.then()
        .statusCode(200)
        .body("more", equalTo(false))
        .body("calls.practiceName", contains(both.other().name(), both.one().name()))
        .body(
            "calls.call.calledBy",
            contains("Invented Person " + otherStaff.id(), "Invented Person " + staff.id()))
        .body("calls.call.state", contains("CONFIRMED", "CONFIRMED"))
        .body("calls.call.email", contains(OTHER_ADDRESS, ADDRESS));

    helper.asAdministrator(
        """
        INSERT INTO transfers.directory_call (id, entry_id, form_id, phone, listing, address,
          called_by, called_at, needs_second, state, ended_at, practice_id)
        SELECT gen_random_uuid(), '%s', gen_random_uuid(), '0255501001', 'https://listing.example',
          'many@old.example', '%s', called_at - n * interval '1 minute', false, 'OVERTAKEN', now(),
          practice_id
        FROM transfers.directory_call, generate_series(1, 50) n WHERE called_by = '%s'\
        """
            .formatted(own, staff.id(), staff.id()));
    var found = new ArrayList<String>();
    var first = getIn(session, "/api/staff/directory/calls");
    first.then().body("more", equalTo(true));
    found.addAll(first.jsonPath().getList("calls.call.id", String.class));
    assertThat(found).hasSize(50);
    var second = getIn(session, "/api/staff/directory/calls?before=" + found.getLast());
    second.then().statusCode(200).body("more", equalTo(false));
    found.addAll(second.jsonPath().getList("calls.call.id", String.class));
    assertThat(found).hasSize(52).doesNotHaveDuplicates();
    getIn(session, "/api/staff/directory/calls?before=" + UUID.randomUUID())
        .then()
        .statusCode(200)
        .body("calls", empty());
  }
}
