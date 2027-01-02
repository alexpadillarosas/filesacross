package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.PASSWORD;
import static com.filesacross.server.testing.SignInHelper.callHelping;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.SignInHelper.startHelping;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.core.signin.Sessions;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.server.access.EndpointRegistry;
import com.filesacross.server.testing.AuthenticatorApp;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The Super Admin acts in a practice, with its settings and accounts only (Story 6.3). */
@ServerTest
class PracticeHelpTest {

  private static final String NAME = remember("Lee Invented-Member");
  private static final String GUEST = remember("lee.member@clinic.example");
  private static final String PHONE = "0255501199";
  private static final String NEW_PHONE = "0255507788";
  private static final String ADMIN = "PRACTICE_ADMIN";
  private static final String STAFF = "STAFF";
  private static final String LOCK =
      "SELECT 1 FROM core.practice WHERE abn = '%s' FOR UPDATE".formatted(TwoPractices.ABN);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject EmailWorker worker;
  @Inject CleanUp cleanUp;
  @Inject Transactions transactions;

  private Both both;
  private AuthenticatorApp app;
  private Person admin;
  private Person staff;
  private String session;
  private String superAdmin;
  private String superAdminId;
  private String help;

  @BeforeEach
  void twoPractices() {
    helper.startEmpty();
    app = helper.account();
    superAdmin = helper.signedIn(app);
    superAdminId =
        helper.asAdministrator("SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'").getFirst();
    both = practices.add();
    admin = practices.person(both.one(), ADMIN);
    staff = practices.person(both.one(), STAFF);
    session = practices.sessionOf(admin);
    practices.checkCompletely(both.one(), PHONE);
    helper.asAdministrator("TRUNCATE core.history");
    help = startHelping(superAdmin, both.one().id());
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private String own(String what) {
    return "/api/staff/practices/%s%s".formatted(both.one().id(), what);
  }

  private Response get(String path) {
    return callHelping(superAdmin, help, "GET", path, null);
  }

  private Response post(String path, Object body) {
    return callHelping(superAdmin, help, "POST", path, body);
  }

  private Response delete(String path) {
    return callHelping(superAdmin, help, "DELETE", path, null);
  }

  private Response leave() {
    return delete("/api/staff/practice-help");
  }

  private Response active() {
    return callHelping(superAdmin, help, "POST", "/api/staff/practice-help/active", null);
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  /**
   * Every row that this mode could change, also of the other practice. The count of wrong tries is
   * also what holds an account, so a row with none can appear.
   */
  private String everything() {
    var rows = new ArrayList<String>();
    for (var table :
        helper.asAdministrator(
            """
            SELECT table_schema || '.' || table_name FROM information_schema.tables
            WHERE table_schema IN ('core', 'transfers') AND table_type = 'BASE TABLE'
              AND table_name NOT IN ('practice_help', 'session', 'sign_in_try') ORDER BY 1\
            """)) {
      rows.addAll(helper.asAdministrator("SELECT t::text FROM %s t ORDER BY 1".formatted(table)));
    }
    return String.join("\n", rows);
  }

  /** What the practice could read: type, kind of actor, who. */
  private List<String> entries() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, actor_id) FROM core.history
        WHERE practice_id = '%s' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(both.one().id()));
  }

  /** What only the platform can read. */
  private List<String> visits() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details ->> 'PAGE') FROM core.history
        WHERE practice_id IS NULL AND type LIKE 'PRACTICE_%' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """);
  }

  private String bySupport(String type) {
    return "%s SUPPORT %s".formatted(type, superAdminId);
  }

  private Map<String, Object> details(String phone) {
    var form = new HashMap<String, Object>();
    form.put("version", version());
    form.put("name", both.one().name());
    form.put("phone", phone);
    return form;
  }

  private int version() {
    return Integer.parseInt(
        helper
            .asAdministrator(
                "SELECT details_version FROM core.practice WHERE id = '%s'"
                    .formatted(both.one().id()))
            .getFirst());
  }

  private static Map<String, Object> invitation(String email, String role) {
    return Map.of("form", UUID.randomUUID(), "name", NAME, "email", email, "role", role);
  }

  private static Map<String, Object> seen(int timesSent, boolean open) {
    return Map.of("timesSent", timesSent, "open", open);
  }

  private Map<String, Object> setting(String name, int value, int seen, String source) {
    var form = new HashMap<String, Object>();
    form.put("setting", name);
    form.put("value", value);
    form.put("seenValue", seen);
    form.put("seenSource", source);
    form.put("pressedBy", SignInHelper.EMAIL);
    return form;
  }

  // ENTER, IDLE and LEFT

  @Test
  void onlyTheTabThatNamesTheEntryActsInThePractice() {
    get("/api/staff/session")
        .then()
        .statusCode(200)
        .body("role", equalTo("SUPER_ADMIN"))
        .body("practice", nullValue())
        .body("helped.practice", equalTo(both.one().id().toString()))
        .body("helped.name", equalTo(both.one().name()))
        .body("helped.endsInSeconds", equalTo(3600))
        .body("helped.suspended", equalTo(false))
        .body("helpEnded", equalTo(false));
    practices.suspend(both.one());
    get("/api/staff/session").then().body("helped.suspended", equalTo(true));
    helper.session(superAdmin).then().body("helped", nullValue()).body("helpEnded", equalTo(false));
    getIn(superAdmin, "/api/staff/practices").then().statusCode(200);
    assertRefused(getIn(superAdmin, own("/details")), 403, "not-allowed");
    // This tab can't begin with another one, or do what only the platform may.
    assertRefused(
        post("/api/staff/practices/%s/help".formatted(both.other().id()), Map.of()),
        403,
        "not-allowed");
    assertRefused(get("/api/staff/practices"), 403, "not-allowed");
    assertRefused(
        postIn(superAdmin, "/api/staff/practices/%s/help".formatted(UUID.randomUUID()), Map.of()),
        404,
        "not-found");
    assertThat(visits()).containsExactly("PRACTICE_HELP_STARTED PERSON");
  }

  /** Whatever the page asks for by itself isn't an activity. */
  @Test
  void itEndsAfter60MinutesAlsoWhileThePageIsOpen() {
    for (var minute = 10; minute < 60; minute += 10) {
      clock.forward(Duration.ofMinutes(10));
      get("/api/staff/session").then().body("helped.endsInSeconds", equalTo(3600 - minute * 60));
      get(own("/details")).then().statusCode(200);
      getIn(superAdmin, "/api/staff/practices").then().statusCode(200);
    }
    clock.forward(Duration.ofMinutes(10).minusSeconds(1));
    get(own("/team")).then().statusCode(200);
    clock.forward(Duration.ofSeconds(1));
    assertEnded();
    cleanUp.runDue();
    // The practice's own list stays empty, and the entry has the time at which it ended.
    assertThat(entries()).isEmpty();
    assertThat(visits())
        .containsExactly(
            "PRACTICE_HELP_STARTED PERSON",
            "PRACTICE_PAGE_SEEN PERSON DETAILS",
            "PRACTICE_PAGE_SEEN PERSON PEOPLE",
            "PRACTICE_HELP_ENDED JOB");
    assertThat(
            helper.asAdministrator(
                "SELECT happened_at = '%s' FROM core.history WHERE type = 'PRACTICE_HELP_ENDED'"
                    .formatted(clock.instant())))
        .containsExactly("t");
    assertThat(helper.asAdministrator("SELECT id FROM core.practice_help")).isEmpty();
    assertEnded();
  }

  private void assertEnded() {
    get("/api/staff/session")
        .then()
        .statusCode(200)
        .body("role", equalTo("SUPER_ADMIN"))
        .body("helped", nullValue())
        .body("helpEnded", equalTo(true));
    assertRefused(get(own("/details")), 403, "help-ended");
    assertRefused(active(), 403, "help-ended");
    assertRefused(post(own("/details"), details(NEW_PHONE)), 403, "help-ended");
  }

  @Test
  void whoeverDoesSomethingGoesOnButNotLongerThanSignedIn() {
    clock.forward(Duration.ofMinutes(59));
    active().then().statusCode(204);
    clock.forward(Duration.ofMinutes(59));
    // A change counts too, also one that was refused.
    assertRefused(delete(own("/team/people/" + admin.id())), 409, "last-practice-admin");
    clock.forward(Duration.ofMinutes(59));
    get("/api/staff/session").then().body("helped.endsInSeconds", equalTo(60));
    for (var time = 0; time < 5; time++) {
      active().then().statusCode(204);
      clock.forward(Duration.ofMinutes(55));
    }
    // 7 hours and 32 minutes have gone, and a session lasts 8.
    active().then().statusCode(204);
    get("/api/staff/session").then().body("helped.endsInSeconds", equalTo(28 * 60));
    clock.forward(Duration.ofMinutes(28));
    assertRefused(get(own("/details")), 401, "not-signed-in");
  }

  @Test
  void theTimeIsTheOneOfTheSetting() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('practice-help.idle', 5)");
    help = startHelping(superAdmin, both.one().id());
    clock.forward(Duration.ofMinutes(5).minusSeconds(1));
    active().then().statusCode(204);
    clock.forward(Duration.ofMinutes(5));
    assertEnded();
  }

  @Test
  void afterLeavingNothingGoesThrough() {
    leave().then().statusCode(204);
    assertEnded();
    assertRefused(leave(), 403, "help-ended");
    assertThat(visits())
        .containsExactly("PRACTICE_HELP_STARTED PERSON", "PRACTICE_HELP_LEFT PERSON");
    assertThat(entries()).isEmpty();
    // The Super Admin is still signed in, and goes on without the entry.
    getIn(superAdmin, "/api/staff/practices").then().statusCode(200);
  }

  @Test
  void signingOutEndsEveryEntry() {
    startHelping(superAdmin, both.other().id());
    helper.signOut(superAdmin).then().statusCode(204);
    assertThat(helper.asAdministrator("SELECT id FROM core.practice_help")).isEmpty();
    assertRefused(get(own("/details")), 401, "not-signed-in");
    // Each is written down at once, as left.
    assertThat(visits())
        .containsExactly(
            "PRACTICE_HELP_STARTED PERSON",
            "PRACTICE_HELP_STARTED PERSON",
            "PRACTICE_HELP_LEFT PERSON",
            "PRACTICE_HELP_LEFT PERSON");
  }

  @Test
  void anotherSignInInTheSameBrowserLeavesThePractice() {
    clock.forward(Duration.ofMinutes(1));
    helper
        .signInWith(
            helper.otherAddress(),
            SignInHelper.COOKIE + "=" + superAdmin,
            Map.of(
                "email",
                SignInHelper.EMAIL,
                "password",
                PASSWORD,
                "code",
                app.codeAt(clock.instant())))
        .then()
        .statusCode(204);
    assertRefused(get(own("/details")), 401, "not-signed-in");
    assertThat(helper.asAdministrator("SELECT id FROM core.practice_help")).isEmpty();
    assertThat(visits())
        .containsExactly("PRACTICE_HELP_STARTED PERSON", "PRACTICE_HELP_LEFT PERSON");
  }

  enum SessionEnd {
    RESET,
    REMOVED,
    EXPIRED
  }

  /** Nobody pressed "Leave", but its end isn't lost with the session. */
  @ParameterizedTest
  @EnumSource(SessionEnd.class)
  void theEndOfTheSessionIsWrittenDownAsTheEndOfTheEntry(SessionEnd end) {
    var began = clock.instant();
    clock.forward(Duration.ofMinutes(1));
    switch (end) {
      case RESET -> helper.reset();
      case REMOVED -> helper.asAdministrator("DELETE FROM core.session WHERE practice_id IS NULL");
      case EXPIRED -> clock.forward(Duration.ofHours(8));
    }
    assertRefused(get(own("/details")), 401, "not-signed-in");
    cleanUp.runDue();
    assertThat(helper.asAdministrator("SELECT id FROM core.practice_help")).isEmpty();
    assertThat(visits()).containsExactly("PRACTICE_HELP_STARTED PERSON", "PRACTICE_HELP_ENDED JOB");
    assertThat(
            helper.asAdministrator(
                "SELECT happened_at = '%s' FROM core.history WHERE type = 'PRACTICE_HELP_ENDED'"
                    .formatted(
                        end == SessionEnd.EXPIRED
                            ? began.plus(Duration.ofHours(1))
                            : clock.instant())))
        .containsExactly("t");
    assertThat(entries()).isEmpty();
  }

  @Test
  void manyEntriesAtOnceEndTheOldest() {
    var last = help;
    for (var time = 0; time < 20; time++) {
      clock.forward(Duration.ofSeconds(1));
      last = startHelping(superAdmin, both.other().id());
    }
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.practice_help"))
        .containsExactly("20");
    assertRefused(get(own("/details")), 403, "help-ended");
    callHelping(superAdmin, last, "GET", "/api/staff/session", null)
        .then()
        .body("helped.name", equalTo(both.other().name()));
    assertThat(visits()).filteredOn("PRACTICE_HELP_ENDED JOB"::equals).hasSize(1);
  }

  /** The one whose time would be over first, which isn't always the one that began first. */
  @Test
  void whereSomebodyDidSomethingLastStaysOpen() {
    clock.forward(Duration.ofSeconds(1));
    var second = startHelping(superAdmin, both.other().id());
    for (var time = 0; time < 18; time++) {
      clock.forward(Duration.ofSeconds(1));
      startHelping(superAdmin, both.other().id());
    }
    clock.forward(Duration.ofSeconds(1));
    active().then().statusCode(204);
    startHelping(superAdmin, both.other().id());
    get(own("/details")).then().statusCode(200);
    callHelping(superAdmin, second, "GET", "/api/staff/session", null)
        .then()
        .body("helpEnded", equalTo(true));
  }

  /** The session ends after the gate has let the request in. */
  @Test
  void withoutASessionNothingBegins() throws Exception {
    for (var time = 0; time < 19; time++) {
      startHelping(superAdmin, both.one().id());
    }
    var before = visits();
    var answer =
        helper.whileItChanges(
            """
            SELECT 1 FROM core.practice_help FOR UPDATE;
            DELETE FROM core.session WHERE practice_id IS NULL\
            """,
            () -> postIn(superAdmin, own("/help"), Map.of()));
    assertRefused(answer, 401, "not-signed-in");
    assertThat(visits()).isEqualTo(before);
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.practice_help"))
        .containsExactly("20");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "DELETE FROM core.practice_help",
        "UPDATE core.practice_help SET ends_at = started_at"
      })
  void whatEndsWhileSomebodyLooksShowsNothing(String end) throws Exception {
    var answer = helper.whileItChanges(end, () -> get(own("/details")));
    assertRefused(answer, 403, "help-ended");
    assertThat(answer.asString()).doesNotContain(both.one().name());
    assertThat(visits()).containsExactly("PRACTICE_HELP_STARTED PERSON");
    // Nor does it go on.
    help = startHelping(superAdmin, both.one().id());
    assertRefused(helper.whileItChanges(end, this::active), 403, "help-ended");
  }

  /** The database gives the practice, and the entry another one. Neither counts then. */
  @Test
  void theEntryOfAnotherPracticeCountsForNothing() {
    var who = SignedIn.helping(UUID.fromString(superAdminId), superAdmin, UUID.fromString(help));
    for (var practice : List.of(both.one(), both.other())) {
      assertThat(
              transactions.<Caller>run(
                  PracticeScope.helping(practice.id()),
                  connection -> Sessions.callerNow(connection, who, clock.instant())))
          .isInstanceOf(
              practice.equals(both.one()) ? Caller.Helper.class : Caller.FormerHelper.class);
    }
  }

  // Everything that this mode changes

  /** What each one calls, below the practice. */
  enum Change {
    SAVE_DETAILS("POST /details"),
    SAVE_REPLY_INBOX("POST /reply-inbox"),
    SEND_ANOTHER_CODE("POST /reply-inbox/another-code"),
    CONFIRM_REPLY_INBOX("POST /reply-inbox/confirm"),
    WITHDRAW_REPLY_INBOX("POST /reply-inbox/withdraw"),
    CHANGE_SETTING("POST /settings"),
    INVITE("POST /team/invitations"),
    SEND_AGAIN("POST /team/invitations/{invitation}/send-again"),
    CANCEL("DELETE /team/invitations/{invitation}"),
    CHANGE_ROLE("POST /team/people/{person}/role"),
    REMOVE("DELETE /team/people/{person}"),
    RESET_STAFF("POST /team/people/{person}/reset"),
    RECORD_CALL("POST /people/{person}/reset/call"),
    RESET_PRACTICE_ADMIN("POST /people/{person}/reset");

    private final String endpoint;

    Change(String endpoint) {
      this.endpoint = endpoint.replace(" ", " /api/staff/practices/{practice}");
    }

    /** No code can be sent for a suspended practice. */
    boolean needsCode() {
      return this == SAVE_REPLY_INBOX || this == SEND_ANOTHER_CODE || this == CONFIRM_REPLY_INBOX;
    }
  }

  /** So that a later endpoint that changes something is in every test below. */
  @Test
  void eachChangeThatIsReachedIsTried() {
    assertThat(
            Stream.concat(
                Arrays.stream(Change.values()).map(change -> change.endpoint),
                Stream.of(
                    // The entry and the session themselves have tests above.
                    "POST /api/staff/practice-help/active",
                    "DELETE /api/staff/practice-help",
                    "DELETE /api/staff/session",
                    // It only reads.
                    "POST /api/staff/practices/{practice}/settings/history")))
        .containsExactlyInAnyOrderElementsOf(
            EndpointRegistry.WHILE_HELPING.stream()
                .filter(endpoint -> !endpoint.startsWith("GET "))
                .toList());
  }

  /** Each one as from a page that was opened just now. */
  private Callable<Response> does(Change what) {
    var inbox = Map.of("inbox", both.one().replyInbox());
    var ofAdmin = own("/people/%s/reset".formatted(admin.id()));
    if (what == Change.RESET_PRACTICE_ADMIN) {
      callFor(admin);
    }
    var ownDetails = details(NEW_PHONE);
    return () ->
        switch (what) {
          case SAVE_DETAILS -> post(own("/details"), ownDetails);
          case SAVE_REPLY_INBOX ->
              post(own("/reply-inbox"), Map.of("address", GUEST, "seen", both.one().replyInbox()));
          case SEND_ANOTHER_CODE ->
              post(
                  own("/reply-inbox/another-code"),
                  Map.of("inbox", both.one().replyInbox(), "codesSent", 1));
          case CONFIRM_REPLY_INBOX ->
              post(
                  own("/reply-inbox/confirm"),
                  Map.of("inbox", both.one().replyInbox(), "code", "123456"));
          case WITHDRAW_REPLY_INBOX -> post(own("/reply-inbox/withdraw"), inbox);
          case CHANGE_SETTING -> post(own("/settings"), setting("SIGNING_CODE", 9, 10, "PRACTICE"));
          case INVITE -> post(own("/team/invitations"), invitation(GUEST, STAFF));
          case SEND_AGAIN ->
              post(
                  own("/team/invitations/%s/send-again".formatted(both.one().invitation())),
                  Map.of("email", GUEST, "timesSent", 1));
          case CANCEL -> delete(own("/team/invitations/" + both.one().invitation()));
          case CHANGE_ROLE ->
              post(own("/team/people/%s/role".formatted(staff.id())), Map.of("role", ADMIN));
          case REMOVE -> delete(own("/team/people/" + staff.id()));
          case RESET_STAFF ->
              post(own("/team/people/%s/reset".formatted(staff.id())), seen(0, false));
          case RECORD_CALL ->
              post(ofAdmin + "/call", Map.of("numberCalled", PHONE, "confirmed", true));
          case RESET_PRACTICE_ADMIN -> post(ofAdmin, seen(0, false));
        };
  }

  private void callFor(Person person) {
    post(
            own("/people/%s/reset/call".formatted(person.id())),
            Map.of("numberCalled", PHONE, "confirmed", true))
        .then()
        .statusCode(200);
  }

  /**
   * As it is in the list that the practice sees: where, kind, about whom, and each value with what
   * was before and after.
   */
  private List<String> shown(Change what) {
    var one = both.one();
    var inbox = one.replyInbox() + "@clinic.example";
    var invited = "Invented Guest " + one.invitation();
    var ofStaff = "Invented Person " + staff.id();
    var ofAdmin = "Invented Person " + admin.id();
    return switch (what) {
      case SAVE_DETAILS ->
          List.of("details PRACTICE_DETAILS_CHANGED null PHONE %s %s".formatted(PHONE, NEW_PHONE));
      case SAVE_REPLY_INBOX ->
          List.of(
              "details REPLY_INBOX_CHANGED null REPLY_INBOX inbox.%s %s".formatted(inbox, GUEST));
      case SEND_ANOTHER_CODE -> List.of("details CODE_SENT_AGAIN null");
      case CONFIRM_REPLY_INBOX ->
          List.of("details REPLY_INBOX_CONFIRMED null REPLY_INBOX checked@clinic.example " + GUEST);
      case WITHDRAW_REPLY_INBOX ->
          List.of(
              "details REPLY_INBOX_WITHDRAWN null REPLY_INBOX inbox.%s checked@clinic.example"
                  .formatted(inbox));
      case CHANGE_SETTING -> List.of("settings 10 9");
      case INVITE ->
          List.of("team INVITATION_SENT %s EMAIL null %s ROLE null STAFF".formatted(NAME, GUEST));
      case SEND_AGAIN ->
          List.of(
              "team INVITATION_SENT_AGAIN " + invited,
              "team EMAIL_CHANGED %s EMAIL %s@clinic.example %s"
                  .formatted(invited, one.invitation(), GUEST));
      case CANCEL -> List.of("team INVITATION_CANCELLED " + invited);
      case CHANGE_ROLE ->
          List.of("team ROLE_CHANGED %s ROLE STAFF PRACTICE_ADMIN".formatted(ofStaff));
      case REMOVE -> List.of("team PERSON_REMOVED %s ROLE STAFF null".formatted(ofStaff));
      case RESET_STAFF -> List.of("team SIGN_IN_RESET " + ofStaff);
      case RECORD_CALL ->
          List.of("team RESET_CALL_RECORDED %s NUMBER_CALLED null %s".formatted(ofAdmin, PHONE));
      case RESET_PRACTICE_ADMIN -> List.of("team SIGN_IN_RESET " + ofAdmin);
    };
  }

  /** Everything in the lists, in the same form. Each entry must say that it was FilesAcross. */
  private List<String> shownTo(String reader) {
    var lines = new ArrayList<String>();
    for (var list : List.of("details", "team")) {
      var answer = getIn(reader, own("/%s/history".formatted(list)));
      answer.then().statusCode(200);
      for (var change : answer.jsonPath().<Map<String, Object>>getList("changes")) {
        assertThat(change).containsEntry("by", "SUPPORT");
        assertThat(change.get("name")).isNull();
        var line =
            new StringBuilder("%s %s %s".formatted(list, change.get("kind"), change.get("about")));
        for (var one : (List<?>) change.get("values")) {
          var value = (Map<?, ?>) one;
          line.append(
              " %s %s %s".formatted(value.get("what"), value.get("before"), value.get("after")));
        }
        lines.add(line.toString());
      }
    }
    var ofSetting = postIn(reader, own("/settings/history"), Map.of("setting", "SIGNING_CODE"));
    ofSetting.then().statusCode(200);
    for (var change : ofSetting.jsonPath().<Map<String, Object>>getList("changes")) {
      assertThat(change).containsEntry("support", true);
      assertThat(change.get("by")).isNull();
      lines.add("settings %s %s".formatted(change.get("oldValue"), change.get("newValue")));
    }
    return lines;
  }

  /** The right code of an address that was entered just now. */
  private Callable<Response> confirmsWithItsCode() {
    var saved =
        post(own("/reply-inbox"), Map.of("address", GUEST, "seen", both.one().replyInbox()));
    saved.then().statusCode(200);
    worker.sendDue();
    var sent = SentEmails.all().stream().filter(email -> email.to().equals(GUEST)).toList();
    assertThat(sent).hasSize(1);
    var form =
        Map.of(
            "inbox",
            saved.jsonPath().getString("newReplyInbox.id"),
            "code",
            SentEmails.codeIn(sent.getFirst()));
    return () -> post(own("/reply-inbox/confirm"), form);
  }

  /** CHANGE, SUSPENDED and HISTORY: each works, for this practice, and says who it was. */
  @ParameterizedTest
  @CsvSource({"false", "true"})
  void eachChangeIsMadeByFilesAcrossAlsoWhileSuspended(boolean suspended) throws Exception {
    for (var what : Change.values()) {
      if (what != Change.SAVE_DETAILS) {
        runNormally();
        twoPractices();
      }
      SentEmails.clear();
      var work = what == Change.CONFIRM_REPLY_INBOX ? confirmsWithItsCode() : does(what);
      if (suspended) {
        practices.suspend(both.one());
      }
      helper.asAdministrator("TRUNCATE core.history");
      var other = rowsOfTheOther();
      var before = everything();
      var answer = work.call();
      if (suspended && what.needsCode()) {
        // Its code would never leave, so it isn't even stored.
        assertRefused(answer, 403, "practice-suspended");
        assertThat(everything()).as(what.name()).isEqualTo(before);
        continue;
      }
      var isWithoutAnswer =
          what == Change.CANCEL || what == Change.CHANGE_ROLE || what == Change.REMOVE;
      assertThat(answer.statusCode())
          .as("%s: %s", what, answer.asString())
          .isEqualTo(isWithoutAnswer ? 204 : 200);
      assertThat(entries())
          .isNotEmpty()
          .allSatisfy(entry -> assertThat(entry).endsWith("SUPPORT " + superAdminId));
      assertThat(rowsOfTheOther()).isEqualTo(other);
      var reader = practices.sessionOf(practices.person(both.one(), ADMIN));
      helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
      assertThat(shownTo(reader)).as(what.name()).containsAll(shown(what));
      // Who it was is never said to the practice.
      for (var path : List.of("/details/history", "/team/history", "/details", "/team")) {
        assertThat(getIn(reader, own(path)).asString())
            .doesNotContain(superAdminId, SignInHelper.EMAIL, "PRACTICE_HELP", "PRACTICE_PAGE");
      }
    }
  }

  /** Not only saved: the emails leave, because without them nobody could join or sign in again. */
  @Test
  void theEmailsOfASuspendedPracticeLeave() throws Exception {
    practices.suspend(both.one());
    SentEmails.clear();
    does(Change.INVITE).call().then().statusCode(200);
    does(Change.RESET_STAFF).call().then().statusCode(200);
    does(Change.RESET_PRACTICE_ADMIN).call().then().statusCode(200);
    worker.sendDue();
    assertThat(SentEmails.all())
        .extracting(Email::to)
        .contains(GUEST, staff.email(), admin.email());
    post(
            own("/team/invitations/%s/send-again".formatted(both.one().invitation())),
            Map.of("email", guest(1), "timesSent", 1))
        .then()
        .statusCode(200);
    worker.sendDue();
    assertThat(SentEmails.all()).extracting(Email::to).contains(guest(1));
  }

  private List<String> rowsOfTheOther() {
    var rows = new ArrayList<String>();
    for (var table :
        helper.asAdministrator(
            """
            SELECT attrelid::regclass FROM pg_attribute JOIN pg_class ON pg_class.oid = attrelid
            WHERE attname = 'practice_id' AND relkind = 'r' ORDER BY 1\
            """)) {
      rows.addAll(
          helper.asAdministrator(
              "SELECT t::text FROM %s t WHERE practice_id = '%s' ORDER BY 1"
                  .formatted(table, both.other().id())));
    }
    return rows;
  }

  /** LEFT: what waited while the mode ended changes nothing. */
  @ParameterizedTest
  @EnumSource(Change.class)
  void whatWaitedWhileLeavingChangesNothing(Change what) throws Exception {
    assertRefusedAfter(what, () -> leave().then().statusCode(204));
  }

  /** The same when the session ended, for example because the Super Admin was reset. */
  @ParameterizedTest
  @EnumSource(Change.class)
  void whatWaitedWhileTheSessionEndedChangesNothing(Change what) throws Exception {
    assertRefusedAfter(
        what, () -> helper.asAdministrator("DELETE FROM core.session WHERE practice_id IS NULL"));
  }

  @ParameterizedTest
  @EnumSource(Change.class)
  void whatWaitedUntilTheTimeWasOverChangesNothing(Change what) throws Exception {
    assertRefusedAfter(what, () -> clock.forward(Duration.ofMinutes(60)));
  }

  private void assertRefusedAfter(Change what, Runnable end) throws Exception {
    var work = does(what);
    var before = new String[1];
    var answer =
        helper.whileOneWaits(
            LOCK,
            work,
            () -> {
              end.run();
              before[0] = everything();
            });
    assertRefused(answer, 403, "help-ended");
    assertThat(everything()).isEqualTo(before[0]);
  }

  /** The other way round: what came first counts, and only then the mode ends. */
  @Test
  void aChangeThatCameFirstCounts() throws Exception {
    var work = does(Change.SAVE_DETAILS);
    work.call().then().statusCode(200);
    leave().then().statusCode(204);
    assertThat(entries()).contains(bySupport("PRACTICE_DETAILS_CHANGED"));
  }

  /**
   * It has passed the check, and isn't committed yet. "Leave" is true only once nothing of it can
   * come any more.
   */
  @Test
  void leavingWaitsForAChangeThatIsUnderWay() throws Exception {
    var answers = helper.whileLocked(rowOf(staff), does(Change.CHANGE_ROLE), this::leave);
    answers.getFirst().get().then().statusCode(204);
    answers.getLast().get().then().statusCode(204);
    assertThat(entries()).containsExactly(bySupport("ROLE_CHANGED"));
    assertThat(
            helper.asAdministrator(
                """
                SELECT type FROM core.history WHERE type IN ('ROLE_CHANGED', 'PRACTICE_HELP_LEFT')
                ORDER BY xmin::text::bigint, cmin::text::bigint\
                """))
        .containsExactly("ROLE_CHANGED", "PRACTICE_HELP_LEFT");
    assertEnded();
  }

  /** Not for ever. Then nothing has ended, and the page says so. */
  @Test
  void leavingThatTakesTooLongEndsNothing() throws Exception {
    helper
        .whileOneWaits(
            rowOf(staff),
            does(Change.CHANGE_ROLE),
            () -> assertRefused(leave(), 503, "temporarily-unavailable"))
        .then()
        .statusCode(204);
    get("/api/staff/session").then().body("helpEnded", equalTo(false));
    leave().then().statusCode(204);
  }

  /** A change needs it only after it was allowed. */
  private static String rowOf(Person person) {
    return "SELECT 1 FROM core.person WHERE id = '%s' FOR UPDATE".formatted(person.id());
  }

  // CHANGE: the same rules as for a Practice Admin

  @Test
  void aCheckedDetailThatChangesNeedsANewCheck() {
    get(own("/details")).then().statusCode(200).body("check.checked", equalTo(true));
    post(own("/details"), details(NEW_PHONE)).then().statusCode(200);
    get(own("/details"))
        .then()
        .body("check.checked", equalTo(false))
        .body("check.stopped", equalTo(true))
        .body("check.changed", contains("PHONE"));
    assertThat(entries())
        .containsExactlyInAnyOrder(
            bySupport("PRACTICE_CHECKS_ENDED"), bySupport("PRACTICE_DETAILS_CHANGED"));

    getIn(session, own("/details/history"))
        .then()
        .statusCode(200)
        .body("more", equalTo(false))
        .body("changes.by.unique()", contains("SUPPORT"))
        .body("changes.name.unique()", contains(nullValue()))
        .body(
            "changes.find { it.kind == 'PRACTICE_DETAILS_CHANGED' }.values",
            equalTo(List.of(Map.of("what", "PHONE", "before", PHONE, "after", NEW_PHONE))))
        .body(
            "changes.find { it.kind == 'PRACTICE_DETAILS_CHANGED' }.at",
            equalTo(clock.instant().toString()));
    // The Super Admin sees the same list, and Staff none.
    assertThat(get(own("/details/history")).asString())
        .isEqualTo(getIn(session, own("/details/history")).asString());
    assertRefused(getIn(practices.sessionOf(staff), own("/details/history")), 403, "not-allowed");
  }

  /** The code goes to the address itself, so whoever can read it there confirms it. */
  @Test
  void aReplyInboxIsConfirmedWithItsCode() throws Exception {
    confirmsWithItsCode().call().then().statusCode(200).body("replyInbox.address", equalTo(GUEST));
    assertThat(entries())
        .contains(bySupport("REPLY_INBOX_CHANGED"), bySupport("REPLY_INBOX_CONFIRMED"));
  }

  @Test
  void aSettingShowsFilesAcrossInItsHistory() {
    post(own("/settings"), setting("TIME_TO_UNDO", 20, 10, "STARTING_VALUE"))
        .then()
        .statusCode(200);
    postIn(session, own("/settings/history"), Map.of("setting", "TIME_TO_UNDO"))
        .then()
        .statusCode(200)
        .body("changes[0].support", equalTo(true))
        .body("changes[0].by", nullValue())
        .body("changes[0].oldValue", equalTo(10))
        .body("changes[0].newValue", equalTo(20));
    // The same limits as for a Practice Admin, and none of the platform's settings.
    assertRefused(
        post(own("/settings"), setting("TIME_TO_UNDO", 61, 20, "PRACTICE")),
        422,
        "setting-out-of-range");
    assertRefused(
        post(own("/settings"), setting("SESSION_LENGTH", 2, 8, "STARTING_VALUE")),
        400,
        "bad-request");
  }

  /** The practice's own time counts at once for its codes, as when it shortens it itself. */
  @Test
  void aShorterTimeForCodesCountsAtOnce() {
    helper.asAdministrator("DELETE FROM core.practice_setting");
    var before =
        helper.asAdministrator(
            """
            INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, made_by, made_at,
              expires_at, practice_id)
            SELECT gen_random_uuid(), 'SIGN_ON_TABLET', gen_random_uuid(),
              sha256(('short' || practice_id)::bytea), id, '%1$s',
              '%1$s'::timestamptz + interval '10 min', practice_id
            FROM core.person WHERE role = 'PRACTICE_ADMIN' RETURNING id\
            """
                .formatted(clock.instant()));
    assertThat(before).hasSize(2);
    post(own("/settings"), setting("SIGNING_CODE", 5, 10, "STARTING_VALUE"))
        .then()
        .statusCode(200)
        .body("everywhere", equalTo(true));
    assertThat(
            helper.asAdministrator(
                """
                SELECT extract(epoch FROM g.expires_at - g.made_at)::int
                FROM core.access_grant g JOIN core.practice p ON p.id = g.practice_id
                WHERE g.id IN ('%s', '%s') ORDER BY p.name\
                """
                    .formatted(before.get(0), before.get(1))))
        .containsExactly("300", "600");
  }

  /** Otherwise the practice would think that its open Requests changed. */
  @Test
  void openRequestsAreNeitherCountedNorChanged() {
    practices.nothingIsSigned();
    helper.asAdministrator("DELETE FROM core.practice_setting");
    var form = setting("REQUEST_TO_SIGN", 20, 14, "STARTING_VALUE");
    form.put("openWork", true);
    helper.asAdministrator("TRUNCATE core.history");
    var before = everything();
    assertRefused(post(own("/settings"), form), 400, "bad-request");
    assertRefused(
        post(own("/settings/open-work"), Map.of("setting", "REQUEST_TO_SIGN")), 403, "not-allowed");
    assertThat(everything()).isEqualTo(before);

    form.put("openWork", false);
    post(own("/settings"), form).then().statusCode(200).body("everywhere", equalTo(true));
    postIn(session, own("/settings/history"), Map.of("setting", "REQUEST_TO_SIGN"))
        .then()
        .body("changes[0].openWork", equalTo(false));
  }

  /** What an Old Practice sees of a Request (Story 3.5). Only the browser that opened it does. */
  @ParameterizedTest
  @ValueSource(strings = {"/request", "/signed-form"})
  void whatWasSentShowsNothing(String what) {
    var one = both.one();
    var path = "/api/visitor/links/" + one.link() + what;
    var visit = practices.openLink(one);
    var before = helper.history();
    for (var host : List.of(Sites.VISITOR_HOST, Sites.STAFF_HOST)) {
      var isRight = host.equals(Sites.VISITOR_HOST);
      var answer =
          Sites.on(host)
              .header("Origin", isRight ? Sites.VISITOR_ORIGIN : Sites.STAFF_ORIGIN)
              .header("Cookie", SignInHelper.COOKIE + "=" + superAdmin)
              .header("FilesAcross-Help", help)
              .contentType("application/json")
              .post(path);
      assertRefused(answer, isRight ? 401 : 404, isRight ? "not-signed-in" : "not-found");
      assertThat(answer.asString())
          .doesNotContain("Invented Patient", "Invented Signer", "1961", one.name());
    }
    assertThat(helper.history()).isEqualTo(before);
    // It is there, for whoever may see it.
    Sites.on(Sites.VISITOR_HOST)
        .header("Origin", Sites.VISITOR_ORIGIN)
        .header("Cookie", visit)
        .contentType("application/json")
        .post(path)
        .then()
        .statusCode(200);
  }

  // Accounts

  private List<String> grantsOf(Person person) {
    return helper.asAdministrator(
        "SELECT concat_ws(' ', purpose, end_reason) FROM core.access_grant WHERE made_by = '%s' AND id = '%s'"
            .formatted(person.id(), both.one().openForm()));
  }

  /** Nobody can go on with a code of somebody who is gone. */
  @ParameterizedTest
  @EnumSource(
      value = Change.class,
      names = {"REMOVE", "RESET_PRACTICE_ADMIN"})
  void theCodeOfWhoeverLeavesOrIsResetEnds(Change what) throws Exception {
    var person = what == Change.REMOVE ? staff : admin;
    helper.asAdministrator(
        "SET session_replication_role = replica; UPDATE core.access_grant SET made_by = '%s' WHERE id = '%s'; SET session_replication_role = DEFAULT"
            .formatted(person.id(), both.one().openForm()));
    assertThat(grantsOf(person)).hasSize(1).noneMatch(grant -> grant.contains(" "));
    does(what).call().then().statusCode(what == Change.REMOVE ? 204 : 200);
    assertThat(grantsOf(person)).hasSize(1).allMatch(grant -> grant.contains(" "));
    assertThat(
            helper.asAdministrator(
                "SELECT id FROM core.visitor_session WHERE grant_id = '%s'"
                    .formatted(both.one().openForm())))
        .isEmpty();
    assertThat(entries()).contains(bySupport("SIGNING_ENDED"));
  }

  /** In the list of the practice too, not only on the page of the platform. */
  @Test
  void noPracticeAdminIsResetWithoutARecordedCall() {
    var before = everything();
    var inList = own("/team/people/%s/reset".formatted(admin.id()));
    var ofPlatform = own("/people/%s/reset".formatted(admin.id()));
    for (var path : List.of(inList, ofPlatform)) {
      assertRefused(post(path, seen(0, false)), 409, "call-needed");
    }
    assertThat(everything()).isEqualTo(before);
    // A call about somebody else, or one that is too old, doesn't count either.
    post(own("/team/people/%s/role".formatted(staff.id())), Map.of("role", ADMIN))
        .then()
        .statusCode(204);
    callFor(staff);
    assertRefused(post(inList, seen(0, false)), 409, "call-needed");
    callFor(admin);
    clock.forward(Duration.ofMinutes(30));
    active().then().statusCode(204);
    clock.forward(Duration.ofMinutes(30));
    for (var path : List.of(inList, ofPlatform)) {
      assertRefused(post(path, seen(0, false)), 409, "call-needed");
    }
    callFor(admin);
    post(ofPlatform, seen(0, false)).then().statusCode(200).body("state", equalTo("RESET"));
    assertThat(helper.stateOf(session)).isEqualTo("ENDED");
  }

  /** The other Practice Admins hear of it, also from here. */
  @Test
  void theOtherPracticeAdminsGetTheEmailAboutAReset() {
    post(own("/team/people/%s/role".formatted(staff.id())), Map.of("role", ADMIN))
        .then()
        .statusCode(204);
    callFor(admin);
    post(own("/people/%s/reset".formatted(admin.id())), seen(0, false)).then().statusCode(200);
    worker.sendDue();
    assertThat(SentEmails.all())
        .filteredOn(email -> email.to().equals(staff.email()))
        .hasSize(1)
        .allSatisfy(email -> assertThat(email.text()).contains("was reset by FilesAcross"));
    assertThat(SentEmails.all())
        .filteredOn(email -> email.to().equals(admin.email()))
        .hasSize(1)
        .allSatisfy(email -> assertThat(email.text()).contains("/reset#"));
  }

  @Test
  void staffAreResetWithoutACallButNeverOnThePageAboutPracticeAdmins() {
    assertRefused(
        post(own("/people/%s/reset".formatted(staff.id())), seen(0, false)), 403, "not-allowed");
    assertRefused(get(own("/people/%s/reset".formatted(staff.id()))), 403, "not-allowed");
    post(own("/team/people/%s/reset".formatted(staff.id())), seen(0, false)).then().statusCode(200);
    worker.sendDue();
    assertThat(SentEmails.all())
        .filteredOn(email -> email.to().equals(admin.email()))
        .hasSize(1)
        .allSatisfy(email ->
            assertThat(email.text())
                .contains("was reset by FilesAcross")
                .doesNotContain("by a Practice Admin"));
  }

  @Test
  void theLastPracticeAdminStaysAndTheSuperAdminIsNotInTheList() {
    var list = get(own("/team"));
    list.then().statusCode(200).body("you", notNullValue());
    assertThat(list.jsonPath().getList("people.id")).doesNotContain(superAdminId);
    assertRefused(delete(own("/team/people/" + admin.id())), 409, "last-practice-admin");
    assertRefused(
        post(own("/team/people/%s/role".formatted(admin.id())), Map.of("role", STAFF)),
        409,
        "last-practice-admin");
    assertRefused(delete(own("/team/people/" + superAdminId)), 404, "not-found");
  }

  @Test
  void whoeverIsInvitedJoinsThatPractice() {
    post(own("/team/invitations"), invitation(GUEST, STAFF)).then().statusCode(200);
    worker.sendDue();
    var account = helper.accountWithCodes(SentEmails.tokenIn(SentEmails.all().getLast()));
    var theirs =
        SignInHelper.sessionIn(
            helper.signIn(GUEST, PASSWORD, account.app().codeAt(clock.instant())));
    helper
        .session(theirs)
        .then()
        .body("role", equalTo(STAFF))
        .body("practice", equalTo(both.one().id().toString()));
    // Nobody of the practice invited them, and the list says who did.
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM core.invitation WHERE email = '%s' AND invited_by IS NULL"
                    .formatted(GUEST)))
        .containsExactly("1");
    getIn(session, own("/team/history"))
        .then()
        .body("changes.find { it.kind == 'INVITATION_SENT' }.by", equalTo("SUPPORT"))
        .body("changes.find { it.kind == 'INVITATION_SENT' }.about", equalTo(NAME))
        // Whoever joined did that alone.
        .body("changes.find { it.kind == 'INVITATION_ACCEPTED' }.by", equalTo("PERSON"))
        .body("changes.find { it.kind == 'INVITATION_ACCEPTED' }.name", equalTo(NAME));
  }

  /** The practice sees where its links went, whoever sent them. */
  @Test
  void theAddressesOfInvitationsAreShownAlsoWhenThePracticeChangesThem() {
    postIn(session, own("/team/invitations"), invitation(GUEST, STAFF)).then().statusCode(200);
    postIn(
            session,
            own("/team/invitations/%s/send-again".formatted(both.one().invitation())),
            Map.of("email", guest(1), "timesSent", 1))
        .then()
        .statusCode(200);
    // One from before the address was kept.
    helper.asAdministrator(
        """
        INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details,
          practice_id)
        VALUES (gen_random_uuid(), 'INVITATION_SENT', '2026-01-01', 'PERSON', '%s', '%s',
          '{"ROLE":"STAFF"}', '%s')\
        """
            .formatted(admin.id(), both.one().invitation(), both.one().id()));
    var list = getIn(session, own("/team/history"));
    list.then()
        .statusCode(200)
        .body("changes.by.unique()", contains("PERSON"))
        .body("changes[-1].values.what", contains("ROLE"));
    assertThat(list.jsonPath().getString("changes.find { it.kind == 'EMAIL_CHANGED' }.values"))
        .contains("before:%s@clinic.example".formatted(both.one().invitation()))
        .contains("after:" + guest(1));
    assertThat(
            list.jsonPath().getString("changes.find { it.about == '%s' }.values".formatted(NAME)))
        .contains("what:EMAIL", "after:" + GUEST)
        .doesNotContain("before:" + GUEST);
  }

  /** Whoever invited somebody still answers for it after support has sent it once more. */
  @Test
  void anInvitationEndsWithWhoeverSentItAlsoAfterSupportSentItAgain() {
    var invited =
        postIn(session, own("/team/invitations"), invitation(GUEST, STAFF))
            .then()
            .statusCode(200)
            .extract()
            .jsonPath()
            .getString("id");
    post(
            own("/team/invitations/%s/send-again".formatted(invited)),
            Map.of("email", GUEST, "timesSent", 1))
        .then()
        .statusCode(200);
    postIn(session, own("/team/people/%s/role".formatted(staff.id())), Map.of("role", ADMIN))
        .then()
        .statusCode(204);
    SignInHelper.deleteIn(practices.sessionOf(staff), own("/team/people/" + admin.id()))
        .then()
        .statusCode(204);
    assertThat(
            helper.asAdministrator(
                "SELECT id FROM core.history WHERE type = 'INVITATION_CANCELLED' AND subject_id = '%s'"
                    .formatted(invited)))
        .hasSize(1);
  }

  /** The practice keeps its own places, and FilesAcross has as many of its own. */
  @Test
  void theDailyLimitOfInvitationsCountsApart() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('invitation.emails-per-day', 10)");
    for (var number = 0; number < 10; number++) {
      post(own("/team/invitations"), invitation(guest(number), STAFF)).then().statusCode(200);
    }
    assertRefused(
        post(own("/team/invitations"), invitation(guest(10), STAFF)), 429, "invitation-limit");
    // Another entry, or another practice's, doesn't give more places here.
    help = startHelping(superAdmin, both.one().id());
    assertRefused(
        post(own("/team/invitations"), invitation(guest(10), STAFF)), 429, "invitation-limit");
    postIn(session, own("/team/invitations"), invitation(guest(11), STAFF)).then().statusCode(200);
  }

  private static String guest(int number) {
    return remember("lee.guest%d@clinic.example".formatted(number));
  }

  @Test
  void theDailyLimitOfResetsCountsApart() {
    helper.asAdministrator(
        "INSERT INTO core.setting VALUES ('reset-link.per-practice-per-day', 10)");
    helper.asAdministrator(
        """
        INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details,
          practice_id)
        SELECT gen_random_uuid(), 'SIGN_IN_RESET', '%s', 'SUPPORT', '%s', gen_random_uuid(), '{}',
          '%s' FROM generate_series(1, 10)\
        """
            .formatted(clock.instant(), superAdminId, both.one().id()));
    var path = own("/team/people/%s/reset".formatted(staff.id()));
    assertRefused(post(path, seen(0, false)), 429, "reset-limit");
    // The page about Practice Admins gives no more places.
    callFor(admin);
    assertRefused(
        post(own("/people/%s/reset".formatted(admin.id())), seen(0, false)), 429, "reset-limit");
    postIn(session, path, seen(0, false)).then().statusCode(200);
  }

  /** Of settings, too: neither of both can use up the places of the other. */
  @ParameterizedTest
  @ValueSource(strings = {"SUPPORT", "PERSON"})
  void theDailyLimitOfSettingsCountsApart(String actor) {
    helper.asAdministrator(
        """
        INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details,
          practice_id)
        SELECT gen_random_uuid(), 'SETTING_CHANGED', '%s', '%s', '%s', '%4$s', '{}', '%4$s'
        FROM generate_series(1, 100)\
        """
            .formatted(
                clock.instant(),
                actor,
                actor.equals("PERSON") ? admin.id() : superAdminId,
                both.one().id()));
    var form = setting("TIME_TO_UNDO", 20, 10, "STARTING_VALUE");
    var bySupport = post(own("/settings"), form);
    form.put("pressedBy", admin.email());
    var byPractice = postIn(session, own("/settings"), form);
    if (actor.equals("SUPPORT")) {
      assertRefused(bySupport, 429, "setting-limit");
      byPractice.then().statusCode(200);
    } else {
      bySupport.then().statusCode(200);
      form.put("value", 21);
      form.put("seenValue", 20);
      form.put("seenSource", "PRACTICE");
      assertRefused(postIn(session, own("/settings"), form), 429, "setting-limit");
    }
  }

  // HISTORY

  @Test
  void eachListSaysThatThereIsMore() {
    for (var type : List.of("PRACTICE_DETAILS_CHANGED", "ROLE_CHANGED")) {
      for (var count : List.of(50, 1)) {
        helper.asAdministrator(
            """
            INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, details,
              practice_id)
            SELECT gen_random_uuid(), '%s', '%s', 'SUPPORT', '%s', '{}', '%s'
            FROM generate_series(1, %s)\
            """
                .formatted(type, clock.instant(), superAdminId, both.one().id(), count));
        var list = type.equals("ROLE_CHANGED") ? "/team/history" : "/details/history";
        getIn(session, own(list))
            .then()
            .statusCode(200)
            .body("changes", hasSize(50))
            .body("more", equalTo(count == 1));
      }
    }
  }

  /** The people who work with the Request see why its code stopped, and not who that was. */
  @Test
  void aRequestShowsThatSupportEndedItsCode() throws Exception {
    helper.asAdministrator(
        "SET session_replication_role = replica; UPDATE core.access_grant SET made_by = '%s' WHERE id = '%s'; SET session_replication_role = DEFAULT"
            .formatted(staff.id(), both.one().openForm()));
    does(Change.REMOVE).call().then().statusCode(204);
    var history =
        postIn(
            session,
            own("/requests/%s/open".formatted(both.one().request())),
            Map.of("page", UUID.randomUUID(), "openedBy", admin.email()));
    history
        .then()
        .statusCode(200)
        .body("history.event", hasItem("SIGNING_ENDED"))
        .body("history.find { it.event == 'SIGNING_ENDED' }.name", nullValue());
    assertThat(history.asString()).doesNotContain(superAdminId, SignInHelper.EMAIL);
  }

  @Test
  void onlyTheSuperAdminSeesTheVisits() {
    get(own("/details")).then().statusCode(200);
    get(own("/details")).then().statusCode(200);
    get(own("/settings")).then().statusCode(200);
    get(own("/team")).then().statusCode(200);
    get(own("/team/history")).then().statusCode(200);
    get(own("/details/history")).then().statusCode(200);
    get(own("/people/%s/reset".formatted(admin.id()))).then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    leave().then().statusCode(204);
    assertThat(entries()).isEmpty();
    var log = getIn(superAdmin, "/api/staff/practice-help/history");
    log.then()
        .statusCode(200)
        .body("more", equalTo(false))
        .body("visits.practiceName.unique()", contains(both.one().name()))
        .body("visits[0].kind", equalTo("PRACTICE_HELP_LEFT"))
        .body("visits[0].at", equalTo(clock.instant().toString()));
    assertThat(log.jsonPath().getList("visits.page", String.class))
        .containsExactlyInAnyOrder(
            null,
            null,
            "DETAILS",
            "SETTINGS",
            "PEOPLE",
            "CHANGES_OF_PEOPLE",
            "CHANGES_OF_DETAILS",
            "RESET");
    // Another entry looks again.
    help = startHelping(superAdmin, both.one().id());
    get(own("/details")).then().statusCode(200);
    assertThat(visits()).filteredOn("PRACTICE_PAGE_SEEN PERSON DETAILS"::equals).hasSize(2);
    for (var path : List.of("/details/history", "/team/history")) {
      getIn(session, own(path)).then().statusCode(200).body("changes", hasSize(0));
    }
  }

  @Test
  void aPracticeAdminSeesWhoOfTheOwnPeopleChangedSomething() {
    postIn(session, own("/team/people/%s/role".formatted(staff.id())), Map.of("role", ADMIN))
        .then()
        .statusCode(204);
    clock.forward(Duration.ofSeconds(1));
    postIn(
            superAdmin,
            "/api/staff/practices/%s/invitations".formatted(both.one().id()),
            Map.of("form", UUID.randomUUID(), "name", NAME, "email", GUEST))
        .then()
        .statusCode(200);
    var list = getIn(session, own("/team/history"));
    list.then()
        .statusCode(200)
        .body("changes.kind", contains("INVITATION_SENT", "ROLE_CHANGED"))
        .body("changes.by", contains("FILESACROSS", "PERSON"))
        .body("changes[1].name", equalTo("Invented Person " + admin.id()))
        .body("changes[1].about", equalTo("Invented Person " + staff.id()))
        .body(
            "changes[1].values",
            equalTo(List.of(Map.of("what", "ROLE", "before", STAFF, "after", ADMIN))));
  }

  // TWO_TABS

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void twoTabsChangeOnlyTheirOwnPractice(boolean first) {
    var second = startHelping(superAdmin, both.other().id());
    var mine = first ? both.one() : both.other();
    var theirs = first ? both.other() : both.one();
    var form = new HashMap<String, Object>();
    form.put("version", 1);
    form.put("name", remember("Invented New Name"));
    var entry = first ? help : second;
    assertRefused(
        callHelping(
            superAdmin,
            entry,
            "POST",
            "/api/staff/practices/%s/details".formatted(theirs.id()),
            form),
        404,
        "not-found");
    callHelping(
            superAdmin, entry, "POST", "/api/staff/practices/%s/details".formatted(mine.id()), form)
        .then()
        .statusCode(200);
    assertThat(
            helper.asAdministrator("SELECT id FROM core.practice WHERE name = 'Invented New Name'"))
        .containsExactly(mine.id().toString());
    // Leaving one doesn't touch the other tab.
    callHelping(superAdmin, entry, "DELETE", "/api/staff/practice-help", null)
        .then()
        .statusCode(204);
    callHelping(superAdmin, first ? second : help, "GET", "/api/staff/session", null)
        .then()
        .body("helped.practice", equalTo(theirs.id().toString()));
  }

  /** At the same moment, on connections that both tabs use in turn. */
  @Test
  void twoTabsAtOnceStayApart() throws Exception {
    var second = startHelping(superAdmin, both.other().id());
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.practice FOR UPDATE",
            () -> post(own("/team/invitations"), invitation(guest(1), STAFF)),
            () ->
                callHelping(
                    superAdmin,
                    second,
                    "POST",
                    "/api/staff/practices/%s/team/invitations".formatted(both.other().id()),
                    invitation(guest(2), STAFF)));
    for (var answer : answers) {
      answer.get().then().statusCode(200);
    }
    for (var number : List.of(1, 2)) {
      assertThat(
              helper.asAdministrator(
                  "SELECT practice_id FROM core.invitation WHERE email = '%s'"
                      .formatted(guest(number))))
          .containsExactly((number == 1 ? both.one() : both.other()).id().toString());
    }
  }

  /** What isn't given wasn't looked at. */
  @Test
  void afterTheEndNothingIsRecordedAsSeen() {
    clock.forward(Duration.ofMinutes(60));
    assertRefused(get(own("/team")), 403, "help-ended");
    assertThat(visits()).containsExactly("PRACTICE_HELP_STARTED PERSON");
  }
}
