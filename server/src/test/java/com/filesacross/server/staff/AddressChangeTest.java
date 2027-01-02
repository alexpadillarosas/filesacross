package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.callHelping;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.SignInHelper.startHelping;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.SendingAddress;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.outside.OutsideLog;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Asked;
import com.filesacross.server.testing.OpenedRequests.How;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.PersonEmails;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.directory.Calls;
import com.filesacross.transfers.directory.ChangeEmails;
import com.filesacross.transfers.directory.ChangeResult;
import com.filesacross.transfers.directory.Changes;
import com.filesacross.transfers.requests.ChangeWork;
import com.filesacross.transfers.requests.ReferenceWork;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Sendings;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Replacing the email address of an Old Practice (Story 3.9, AD-14), with three practices: one that
 * proposes it, one that can have an open Request to the old address, and one that has none.
 */
@ServerTest
class AddressChangeTest {

  private static final Asked CLINIC =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000aa"),
          "Middle Street Clinic",
          "Dubbo",
          "0255501010",
          "7KQ-4TX");
  private static final Asked ROOMS =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000bb"),
          "Harbour Rooms",
          "Nowra",
          "0255501234",
          "QQQ-QQQ");

  /** The same Old Practice, asked by the other practice. */
  private static final Asked OF_OTHER =
      new Asked(CLINIC.entry(), CLINIC.name(), CLINIC.suburb(), CLINIC.phone(), "4TX-7KQ");

  private static final UUID ENTRY = CLINIC.entry();
  private static final String NEW = remember("new.desk@middle.example");
  private static final String NEWER = remember("records.team@middle.example");
  private static final String LISTING = "https://listing.example/middle";
  private static final String CHANGES = "/api/staff/directory/changes/";
  private static final String ABN = remember("98999999903");
  private static final String JOB = " JOB {}";
  private static final Duration DAY = Duration.ofDays(1);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject Transactions transactions;
  @Inject EmailWorker emails;
  @Inject PersonEmails people;
  @Inject Sendings sendings;
  @Inject ChangeWork work;
  @Inject ReferenceWork references;
  @Inject Outbox outbox;
  @Inject EmailSender recording;
  @Inject SendingAddress from;
  @Inject UploadLinks links;
  @Inject @Any Instance<ModuleEmails> modules;
  @Inject Gate gate;
  @Inject Calls calls;
  @Inject Changes changes;
  @Inject ChangeEmails changeEmails;
  @Inject History history;
  @Inject OutsideLog log;
  @Inject RequestLifecycle lifecycle;

  private final List<EmailReports.Report> reports = new ArrayList<>();
  private Both both;
  private Practice practice;
  private Practice third;
  private Person admin;
  private Person staff;
  private Person otherStaff;
  private Person thirdStaff;
  private Person superAdmin;
  private String address;

  /** Of the practice that proposes: one to the clinic, and one to somebody else. */
  private Opened own;

  private Opened elsewhere;

  @BeforeEach
  void threePractices() {
    // Later, because some of these press the real button that suspends.
    helper.startEmptyLater();
    superAdmin = null;
    both = practices.add();
    practice = both.one();
    third = practices.add(remember("Invented Practice Three"), ABN);
    practices.nothingIsSigned();
    helper.asAdministrator("DELETE FROM transfers.address_change");
    helper.asAdministrator("TRUNCATE transfers.past_hold");
    helper.asAdministrator("DELETE FROM core.email");
    practices.checkCompletely(third, "0255501177");
    var sent = requests.open(practice, How.DRAWN, List.of(CLINIC, ROOMS));
    own = sent.get(0);
    elsewhere = sent.get(1);
    admin = practices.person(practice, "PRACTICE_ADMIN");
    staff = practices.person(practice, "STAFF");
    otherStaff = practices.person(both.other(), "STAFF");
    thirdStaff = practices.person(third, "STAFF");
    address = addressNow();
    reports.clear();
    forgetWhatWas();
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private void forgetWhatWas() {
    SentEmails.clear();
    helper.asAdministrator("TRUNCATE core.history, core.outside_entry");
    helper.asAdministrator("UPDATE core.outside_counter SET last_number = 0");
  }

  /** The other practice has the same Old Practice's link open too. */
  private Opened otherHasOne() {
    var opened = requests.open(both.other(), How.DRAWN, List.of(OF_OTHER)).getFirst();
    forgetWhatWas();
    return opened;
  }

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  private String count(String rows) {
    return one("SELECT count(*) FROM " + rows);
  }

  private String addressNow() {
    return one("SELECT address FROM transfers.directory_address WHERE entry_id = '" + ENTRY + "'");
  }

  private String markNow() {
    return one("SELECT mark FROM transfers.directory_address WHERE entry_id = '" + ENTRY + "'");
  }

  /** What is stored about the proposals, the oldest first. */
  private List<String> states() {
    return helper.asAdministrator(
        "SELECT state FROM transfers.address_change ORDER BY proposed_at, id");
  }

  /** A new one each time, because the last one can be long over. */
  private String as(Person person) {
    return practices.sessionOf(person);
  }

  private String asSuperAdmin() {
    if (superAdmin == null) {
      helper.account();
      superAdmin =
          new Person(
              UUID.fromString(one("SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'")),
              SignInHelper.EMAIL,
              null);
    }
    return as(superAdmin);
  }

  private static String path(Practice practice, String what) {
    return "/api/staff/practices/%s/%s".formatted(practice.id(), what);
  }

  private static Map<String, Object> details(String email) {
    return new HashMap<>(Map.of("called", true, "listing", LISTING, "email", email));
  }

  /** Of a call. */
  private static Map<String, Object> form(Person who, String email) {
    return new HashMap<>(
        Map.of("form", UUID.randomUUID(), "typedBy", who.email(), "details", details(email)));
  }

  /**
   * Of a proposal.
   *
   * @param shown the old address on the page of whoever proposes it
   */
  private static Map<String, Object> form(Person who, String shown, String email) {
    var form = form(who, email);
    form.put("oldEmail", shown);
    return form;
  }

  private Response propose(Practice by, Person who, Object form) {
    return postIn(as(who), path(by, "directory/entries/%s/changes".formatted(ENTRY)), form);
  }

  private Response propose(Practice by, Person who, String email) {
    return propose(by, who, form(who, addressNow(), email));
  }

  /** By the Practice Admin. */
  private String proposed(String email) {
    return proposed(email, "CHANGE_PROPOSED");
  }

  /** The problem of an address that is stopped already says more than the hold. */
  private String proposed(String email, String state) {
    var answer = propose(practice, admin, email);
    answer
        .then()
        .statusCode(200)
        .body("address", equalTo(state))
        .body("change.state", equalTo("WAITING"));
    return answer.jsonPath().getString("change.id");
  }

  private Response decide(Person who, String change, boolean approved) {
    return postIn(
        as(who),
        path(practice, "directory/changes/%s/decide".formatted(change)),
        Map.of("approved", approved, "pressedBy", who.email()));
  }

  private Response takeBack(Person who, String change) {
    return postIn(
        as(who),
        path(practice, "directory/changes/%s/take-back".formatted(change)),
        Map.of("pressedBy", who.email()));
  }

  private Response superAdminDecides(String change, boolean approved) {
    return postIn(
        asSuperAdmin(),
        CHANGES + "%s/%s/decide".formatted(practice.id(), change),
        Map.of("approved", approved, "pressedBy", SignInHelper.EMAIL));
  }

  private Response reverse(String change) {
    return postIn(
        asSuperAdmin(),
        CHANGES + "%s/%s/reverse".formatted(practice.id(), change),
        Map.of("pressedBy", SignInHelper.EMAIL));
  }

  private String replaced(String email) {
    var change = proposed(email);
    decide(staff, change, true).then().statusCode(200).body("change.state", equalTo("APPROVED"));
    assertThat(addressNow()).isEqualTo(email);
    return change;
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  private static String stateOf(Opened opened) {
    var answer = opened.reopen();
    answer.then().statusCode(200);
    return answer.jsonPath().getString("state");
  }

  private static int look(Opened opened) {
    return opened.call("GET", "", null).statusCode();
  }

  private JsonPath page(Practice of, Person who, Opened request) {
    var answer =
        postIn(
            as(who),
            path(of, "requests/%s/open".formatted(request.request())),
            Map.of("page", UUID.randomUUID(), "openedBy", who.email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private JsonPath page() {
    return page(practice, staff, own);
  }

  private List<String> historyOf(Object subject) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE subject_id = '%s' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(subject));
  }

  /** Everything that a refusal could change. Opening a page and staying in it aren't in it. */
  private List<String> everything() {
    return helper.asAdministrator(
        """
        SELECT t::text FROM transfers.address_change t
        UNION ALL SELECT t::text FROM transfers.directory_address t
        UNION ALL SELECT t::text FROM transfers.directory_call t
        UNION ALL SELECT t::text FROM transfers.stopped_mailbox t
        UNION ALL SELECT t::text FROM transfers.request t UNION ALL SELECT t::text FROM core.history t
        UNION ALL SELECT t::text FROM core.access_grant t
        UNION ALL SELECT t::text FROM core.access_code t
        UNION ALL SELECT t::text FROM core.remembered_browser t
        UNION ALL SELECT t::text FROM core.email t UNION ALL SELECT t::text FROM core.outside_entry t
        ORDER BY 1\
        """);
  }

  private EmailWorker workerWith(EmailSender sender) {
    var given =
        new EmailReports() {
          @Override
          public List<Report> next() {
            return List.copyOf(reports);
          }

          @Override
          public void remove(Report report) {
            reports.remove(report);
          }
        };
    return new EmailWorker(transactions, outbox, sender, given, from, links, modules, gate, clock);
  }

  /** The provider says something about the newest email of this kind. */
  private void report(Object about, String template, EmailReports.Kind kind) {
    var id =
        one(
            """
            SELECT message_id FROM core.email WHERE about_id = '%s' AND template = '%s'
            ORDER BY id DESC LIMIT 1\
            """
                .formatted(about, template));
    reports.add(new EmailReports.Report(id, kind, "receipt"));
    workerWith(recording).readReports();
    assertThat(reports).isEmpty();
  }

  private void asApplication(Practice as, String sql) {
    transactions.run(
        PracticeScope.of(as.id()),
        connection -> {
          try (var statement = connection.createStatement()) {
            return statement.executeUpdate(sql);
          }
        });
  }

  // PROPOSE

  /** Nothing is touched, and nothing works from that moment on. */
  @Test
  void aProposalPutsEveryOpenRequestOnHoldAtOnce() {
    var theirs = otherHasOne();
    var mark = markNow();
    var visits = count("core.link_visit");
    var browsers = count("core.remembered_browser");
    var opened = List.of(own, theirs);
    for (var each : opened) {
      assertThat(stateOf(each)).isEqualTo("WORKS");
      assertThat(look(each)).isEqualTo(200);
    }

    var change = proposed(" New.Desk@Middle.example ");
    assertThat(addressNow()).isEqualTo(address);
    assertThat(markNow()).isEqualTo(mark);
    for (var each : opened) {
      each.reopen()
          .then()
          .body("state", equalTo("ON_HOLD"))
          .body("practice.phone", equalTo("(02) 5550 1199"))
          .body("visit", nullValue());
      assertRefused(each.call("GET", "", null), 401, "not-signed-in");
      assertRefused(
          each.post("/code", Map.of("token", each.token(), "codesSent", 1)), 409, "link-changed");
      assertRefused(
          each.post("/answer", Map.of("kind", "NO_RECORDS", "press", UUID.randomUUID())),
          401,
          "not-signed-in");
    }
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(count("core.link_visit")).isEqualTo(visits);
    assertThat(count("core.remembered_browser")).isEqualTo(browsers);
    assertThat(stateOf(elsewhere)).isEqualTo("WORKS");
    // The proposal is about the entry, and only for the practice that made it.
    assertThat(historyOf(ENTRY)).containsExactly("SHARED_ENTRY_CHANGE_PROPOSED PERSON {}");
    assertThat(states()).containsExactly("PENDING");

    // For the page that shows both addresses before anybody decides.
    getIn(as(staff), path(practice, "directory/changes/waiting"))
        .then()
        .statusCode(200)
        .body("changes.id", contains(change))
        .body("changes.own", contains(false))
        .body("changes.oldEmail", contains(address))
        .body("changes.newEmail", contains(NEW))
        .body("changes.phone", contains(CLINIC.phone()))
        .body("changes.listing", contains(LISTING))
        .body("changes.proposedBy", contains("Invented Person " + admin.id()));
    getIn(as(admin), path(practice, "directory/changes/waiting"))
        .then()
        .body("changes.own", contains(true));
  }

  /** The page of each practice says it, and the job writes it down later, once. */
  @Test
  void theRequestSaysThatAChangeIsProposed() {
    var theirs = otherHasOne();
    proposed(NEW);
    for (var time = 0; time < 2; time++) {
      assertThat(page().getString("sent.addressNews")).isEqualTo("PROPOSED");
      assertThat(page(both.other(), otherStaff, theirs).getString("sent.addressNews"))
          .isEqualTo("PROPOSED");
      assertThat(page(practice, staff, elsewhere).getString("sent.addressNews")).isNull();
      work.runDue();
    }
    for (var each : List.of(own, theirs)) {
      assertThat(historyOf(each.request())).contains("ADDRESS_ON_HOLD" + JOB);
      assertThat(historyOf(each.request())).filteredOn(line -> line.contains("HOLD")).hasSize(1);
    }
    assertThat(historyOf(elsewhere.request())).noneMatch(line -> line.contains("ADDRESS"));
    getIn(as(otherStaff), path(both.other(), "directory/entries/" + ENTRY))
        .then()
        .statusCode(200)
        .body("address", equalTo("CHANGE_PROPOSED"))
        .body("oldPractice.email", equalTo(address))
        .body("change", nullValue());
  }

  /** The List and the Map notice it, although no Request was touched. */
  @Test
  void aHoldChangesTheMarkOfTheOpenRequests() {
    var marks = new ArrayList<String>();
    Runnable read =
        () -> marks.add(getIn(as(staff), path(practice, "requests/open/mark")).asString());
    read.run();
    read.run();
    var change = proposed(NEW);
    read.run();
    getIn(as(staff), path(practice, "requests/open"))
        .then()
        .body("requests.find { it.id == '%s' }.onHold".formatted(own.request()), equalTo(true));
    takeBack(admin, change).then().statusCode(200);
    read.run();
    assertThat(marks.get(0)).isEqualTo(marks.get(1)).isEqualTo(marks.get(3));
    assertThat(marks.get(2)).isNotEqualTo(marks.get(0));
  }

  /** What can't be proposed, and why. Nothing is saved, also not by the question before. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "entry-same-address",
        "entry-own-email person",
        "entry-own-email inbox",
        "entry-email-stopped",
        "entry-no-address",
        "entry-doubtful",
        "entry-change-waits"
      })
  void whatCannotBeProposed(String why) {
    var email = NEW;
    switch (why) {
      case "entry-same-address" -> email = " " + address.toUpperCase(Locale.ROOT) + " ";
      case "entry-own-email person" -> email = staff.email();
      case "entry-own-email inbox" -> {
        email = inbox();
      }
      case "entry-email-stopped" ->
          helper.asAdministrator(
              "INSERT INTO transfers.stopped_mailbox VALUES ('%s', 'COMPLAINT')".formatted(NEW));
      case "entry-no-address" ->
          helper.asAdministrator(
              "DELETE FROM transfers.directory_address WHERE entry_id = '%s'".formatted(ENTRY));
      case "entry-doubtful" -> helper.asAdministrator(TwoPractices.MARKED);
      default -> practices.proposeAddress(third, ENTRY, NEWER);
    }
    var before = everything();
    var code = why.split(" ")[0];
    assertRefused(
        postIn(
            as(admin),
            path(practice, "directory/entries/%s/changes/check".formatted(ENTRY)),
            details(email)),
        409,
        code);
    assertRefused(propose(practice, admin, form(admin, address, email)), 409, code);
    assertThat(everything()).isEqualTo(before);
  }

  @Test
  void everythingMissingIsNamedTogether() {
    var form = form(admin, address, NEW);
    form.put("details", Map.of("called", false, "listing", "middle.example", "email", "records"));
    var before = everything();
    propose(practice, admin, form)
        .then()
        .statusCode(422)
        .body("code", equalTo("entry-call-wrong"))
        .body("wrong", contains("CALL_MISSING", "LISTING_WRONG", "EMAIL_WRONG"));
    assertThat(everything()).isEqualTo(before);
  }

  /** So that the page can show both, before anything is on hold. */
  @Test
  void theQuestionBeforeSavesNothing() {
    var before = everything();
    postIn(
            as(admin),
            path(practice, "directory/entries/%s/changes/check".formatted(ENTRY)),
            details(" New.Desk@Middle.example "))
        .then()
        .statusCode(200)
        .body("oldEmail", equalTo(address))
        .body("newEmail", equalTo(NEW))
        .body("listing", equalTo(LISTING));
    assertThat(everything()).isEqualTo(before);
  }

  /** SECOND_ONE: from the same practice and from another one, with the same words. */
  @Test
  void onlyOneCanWait() {
    proposed(NEW);
    var before = everything();
    var answers = new ArrayList<String>();
    for (var who : List.of(staff, thirdStaff)) {
      var answer = propose(who == staff ? practice : third, who, NEWER);
      assertRefused(answer, 409, "entry-change-waits");
      answers.add(answer.asString());
    }
    assertThat(answers.get(0)).isEqualTo(answers.get(1));
    assertThat(everything()).isEqualTo(before);
  }

  @Test
  void twoPracticesAtTheSameMomentProposeOne() throws Exception {
    var ofPractice = as(admin);
    var ofThird = as(thirdStaff);
    var path = "directory/entries/%s/changes".formatted(ENTRY);
    var answers =
        helper.whileLocked(
            lockOfEntry(),
            () -> postIn(ofPractice, path(practice, path), form(admin, address, NEW)),
            () -> postIn(ofThird, path(third, path), form(thirdStaff, address, NEWER)));
    answers.getFirst().get().then().statusCode(200);
    assertRefused(answers.getLast().get(), 409, "entry-change-waits");
    assertThat(states()).containsExactly("PENDING");
  }

  private static String lockOfEntry() {
    return "SELECT pg_advisory_xact_lock(hashtextextended('filesacross directory entry %s', 0))"
        .formatted(ENTRY);
  }

  /** The answer was lost, and the page sends the same again. */
  @Test
  void theSameFormProposesOnce() {
    var form = form(admin, address, NEW);
    var first = propose(practice, admin, form).jsonPath().getString("change.id");
    propose(practice, admin, form).then().statusCode(200).body("change.id", equalTo(first));
    form.put("details", details(NEWER));
    assertRefused(propose(practice, admin, form), 409, "form-used");
    takeBack(admin, first).then().statusCode(200);
    form.put("details", details(NEW));
    // What became of it, and not another one.
    propose(practice, admin, form)
        .then()
        .statusCode(200)
        .body("change.state", equalTo("TAKEN_BACK"));
    assertThat(states()).containsExactly("TAKEN_BACK");
    assertThat(historyOf(ENTRY)).hasSize(2);
  }

  /** One limit for both, because each is a call. */
  @Test
  void aProposalCountsAsACall() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('shared-entry-call.per-day', 10)");
    helper.asAdministrator("TRUNCATE transfers.directory_call");
    for (var time = 0; time < 10; time++) {
      takeBack(admin, proposed(NEW)).then().statusCode(200);
    }
    assertRefused(propose(practice, staff, NEW), 429, "entry-call-limit");
    var there = "directory/entries/%s/calls".formatted(both.other().directoryEntry());
    assertRefused(
        postIn(as(staff), path(practice, there), form(staff, NEW)), 429, "entry-call-limit");
    clock.forward(DAY);
    propose(practice, staff, NEW).then().statusCode(200);
  }

  /** Other calls of the practice can say nothing more about it, so this is the only way. */
  @Test
  void aStoppedAddressCanBeReplaced() {
    report(own.request(), "REQUEST", EmailReports.Kind.RETURNED);
    assertThat(stateOf(own)).isEqualTo("ENDED");
    var change = proposed(NEW, "STOPPED");
    assertThat(stateOf(own)).isEqualTo("ENDED");
    decide(staff, change, true).then().statusCode(200).body("address", equalTo("CONFIRMED"));
    assertThat(one("SELECT count(*) FROM transfers.directory_address WHERE problem IS NOT NULL"))
        .isEqualTo("0");
    // Nobody writes to it any more, so it hears nothing, and it stays known as stopped.
    assertThat(count("core.email WHERE template = 'ADDRESS_REPLACED'")).isEqualTo("0");
    assertThat(helper.asAdministrator("SELECT address || problem FROM transfers.stopped_mailbox"))
        .containsExactly(address + "RETURNED");
    assertRefused(propose(practice, admin, address), 409, "entry-email-stopped");
    var there = "directory/entries/%s/calls".formatted(both.other().directoryEntry());
    assertRefused(
        postIn(as(staff), path(practice, there), form(staff, address)), 409, "entry-email-stopped");
  }

  // APPROVE and EFFECT

  /** Nobody else waits for anything, so two people of one practice are enough. */
  @Test
  void aSecondPersonReplacesTheAddress() {
    var change = proposed(NEW);
    var mark = markNow();
    clock.forward(Duration.ofMinutes(5));
    for (var time = 0; time < 2; time++) {
      decide(staff, change, true)
          .then()
          .statusCode(200)
          .body("address", equalTo("CONFIRMED"))
          .body("oldPractice.email", equalTo(NEW))
          .body("change.state", equalTo("APPROVED"))
          .body("change.secondBy", equalTo("Invented Person " + staff.id()))
          .body("change.decidedBySuperAdmin", equalTo(false));
    }
    assertThat(addressNow()).isEqualTo(NEW);
    assertThat(markNow()).isNotEqualTo(mark);
    assertThat(historyOf(ENTRY))
        .containsExactly(
            "SHARED_ENTRY_CHANGE_PROPOSED PERSON {}", "SHARED_ENTRY_CHANGE_APPROVED PERSON {}");
    assertRefused(decide(staff, change, false), 409, "entry-change-decided");
    assertRefused(takeBack(admin, change), 409, "entry-change-decided");
    assertRefused(superAdminDecides(change, false), 409, "entry-change-decided");
  }

  /** Of the call, not of the approval. That of the earlier address isn't kept. */
  @Test
  void theDayOfTheCallIsKept() {
    var day =
        "SELECT coalesce(confirmed_on::text, '-') FROM transfers.directory_address"
            + " WHERE entry_id = '"
            + ENTRY
            + "'";
    var midnight = clock.instant().truncatedTo(ChronoUnit.DAYS);
    // In Sydney it is the next day already.
    clock.stopAt(midnight.plus(Duration.ofMinutes(13 * 60 + 30)));
    var change = proposed(NEW);
    clock.forward(DAY);
    decide(staff, change, true).then().statusCode(200);
    assertThat(one(day)).isEqualTo(midnight.plus(DAY).toString().substring(0, 10));
    reverse(change).then().statusCode(200);
    assertThat(one(day)).isEqualTo("-");
  }

  /** Before any job has run, everything that was sent is dead, in every practice. */
  @Test
  void theEffectEndsAllOldAccessAtOnce() {
    var theirs = otherHasOne();
    var change = proposed(NEW);
    decide(staff, change, true)
        .then()
        .statusCode(200)
        .body("change.state", equalTo("WAITS_FOR_SUPER_ADMIN"))
        .body("address", equalTo("CHANGE_PROPOSED"));
    assertThat(stateOf(own)).isEqualTo("ON_HOLD");
    superAdminDecides(change, true).then().statusCode(200).body("state", equalTo("APPROVED"));

    for (var each : List.of(own, theirs)) {
      assertDead(each);
    }
    assertThat(stateOf(elsewhere)).isEqualTo("WORKS");
    assertThat(page().getString("sent.addressNews")).isEqualTo("REPLACED");
    assertThat(page().getString("status")).isEqualTo("OPENED");
    for (var time = 0; time < 2; time++) {
      work.runDue();
    }
    for (var each : List.of(own, theirs)) {
      assertThat(historyOf(each.request())).contains("ADDRESS_REPLACED" + JOB);
      assertThat(count("core.link_visit WHERE grant_id = '%s'".formatted(each.link())))
          .isEqualTo("0");
      assertThat(count("core.remembered_browser WHERE grant_id = '%s'".formatted(each.link())))
          .isEqualTo("0");
    }
    assertThat(historyOf(theirs.request()))
        .filteredOn(line -> line.startsWith("ADDRESS"))
        .hasSize(1);

    // Only the old one hears of it, and of nothing else.
    emails.sendDue();
    var told = SentEmails.all();
    assertThat(told).hasSize(1);
    assertThat(told.getFirst().to()).isEqualTo(address);
    var text = told.getFirst().subject() + "\n" + told.getFirst().text();
    assertThat(text)
        .contains(CLINIC.name())
        .doesNotContain(
            NEW, practice.name(), both.other().name(), CLINIC.reference(), OF_OTHER.reference())
        .doesNotContain(OpenedRequests.PATIENT, "Zo", "5550", "#", "/upload", change);
    assertThat(
            helper.asAdministrator(
                "SELECT kind || ' ' || subject_id || ' ' || mark FROM core.outside_entry"))
        .containsExactly("ADDRESS_REPLACED %s %s".formatted(ENTRY, oldMarkOf(change)));
  }

  private String oldMarkOf(String change) {
    return one("SELECT old_mark FROM transfers.address_change WHERE id = '%s'".formatted(change));
  }

  private static void assertDead(Opened each) {
    each.reopen().then().statusCode(200).body("state", equalTo("ENDED")).body("visit", nullValue());
    assertRefused(each.call("GET", "", null), 401, "not-signed-in");
    assertRefused(
        each.post("/code", Map.of("token", each.token(), "codesSent", 1)), 409, "link-changed");
    assertRefused(
        each.post("/enter", Map.of("token", each.token(), "code", "012345", "remember", true)),
        409,
        "link-changed");
  }

  /** A report about the news never stops the address, because a reversal can bring it back. */
  @Test
  void aReportAboutTheNewsStopsNothing() {
    var change = replaced(NEW);
    emails.sendDue();
    for (var kind : List.of(EmailReports.Kind.RETURNED, EmailReports.Kind.COMPLAINT)) {
      report(change, "ADDRESS_REPLACED", kind);
    }
    assertThat(count("transfers.stopped_mailbox")).isEqualTo("0");
    reverse(change).then().statusCode(200);
    report(change, "ADDRESS_REPLACED", EmailReports.Kind.COMPLAINT);
    assertThat(count("transfers.directory_address WHERE problem IS NOT NULL")).isEqualTo("0");
  }

  /** The other practice has a Request in each status when the second person approves. */
  @ParameterizedTest
  @EnumSource(Status.class)
  void onlyOpenRequestsOfOthersNeedTheSuperAdmin(Status status) {
    var theirs = otherHasOne();
    var change = proposed(NEW);
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET status = '%s', closed_reason = %s WHERE id = '%s'\
        """
            .formatted(
                status, status == Status.CLOSED ? "'CLOSED_BY_STAFF'" : "NULL", theirs.request()));
    var isOpen =
        switch (status) {
          // A refused one can be sent again, and then it goes to the new address.
          case SENT, OPENED, CANNOT_UPLOAD, BEING_CHECKED, REFUSED -> true;
          case NEW_FROM_WEBSITE,
              WAITING_FOR_SIGNATURE,
              READY_TO_SEND,
              RECEIVED,
              NOT_COLLECTED,
              COMPLETE,
              CLOSED ->
              false;
        };
    getIn(asSuperAdmin(), CHANGES + "waiting")
        .then()
        .body("changes.requests", contains(isOpen ? 2 : 1))
        .body("changes.practices", contains(isOpen ? 2 : 1));
    decide(staff, change, true)
        .then()
        .statusCode(200)
        .body("change.state", equalTo(isOpen ? "WAITS_FOR_SUPER_ADMIN" : "APPROVED"));
    assertThat(addressNow()).isEqualTo(isOpen ? address : NEW);
  }

  /** As the second person, their word alone is enough, also when others wait. */
  @Test
  void theSuperAdminAloneCanBeTheSecondPerson() {
    otherHasOne();
    var change = proposed(NEW);
    getIn(asSuperAdmin(), CHANGES + "waiting")
        .then()
        .statusCode(200)
        .body("more", equalTo(false))
        .body("changes.practice", contains(practice.id().toString()))
        .body("changes.practiceName", contains(practice.name()))
        .body("changes.requests", contains(2))
        .body("changes.practices", contains(2))
        .body("changes.sharedEmail", contains(false))
        .body("changes.change.id", contains(change))
        .body("changes.change.own", contains(false));
    for (var time = 0; time < 2; time++) {
      superAdminDecides(change, true)
          .then()
          .statusCode(200)
          .body("state", equalTo("APPROVED"))
          .body("decidedBySuperAdmin", equalTo(true))
          .body("secondBy", nullValue());
    }
    assertThat(addressNow()).isEqualTo(NEW);
    getIn(asSuperAdmin(), CHANGES + "waiting").then().body("changes", empty());
    getIn(asSuperAdmin(), CHANGES + "ended")
        .then()
        .body("changes.change.id", contains(change))
        // How many went to the new address, for a wrong approval.
        .body("changes.requests", contains(0));
  }

  /** The practice hears the same, whatever the reason is, and has done its part. */
  @Test
  void onceTheSuperAdminMustDecideNobodyElseDoes() {
    otherHasOne();
    var change = proposed(NEW);
    decide(staff, change, true).then().statusCode(200);
    decide(staff, change, true)
        .then()
        .statusCode(200)
        .body("change.state", equalTo("WAITS_FOR_SUPER_ADMIN"));
    var somebody = addPerson(practice, remember("fourth@clinic.example"), "STAFF");
    for (var who : List.of(staff, somebody)) {
      assertRefused(decide(who, change, false), 409, "entry-change-decided");
    }
    assertThat(historyOf(ENTRY)).contains("SHARED_ENTRY_CHANGE_SECONDED PERSON {}");
    assertThat(addressNow()).isEqualTo(address);
    // The proposer can still take it back, and the Super Admin reject it.
    superAdminDecides(change, false).then().statusCode(200).body("state", equalTo("REJECTED"));
    assertThat(stateOf(own)).isEqualTo("WORKS");
  }

  /** The other one was withdrawn after the second person had approved: it stays as it is. */
  @Test
  void whatNeededTheSuperAdminStillDoes() {
    var theirs = otherHasOne();
    var change = proposed(NEW);
    decide(staff, change, true).then().statusCode(200);
    postIn(
            as(otherStaff),
            path(both.other(), "requests/%s/withdraw".formatted(theirs.request())),
            Map.of(
                "status",
                "OPENED",
                "since",
                helper.sinceOf(theirs.request()),
                "telling",
                "EMAIL",
                "pressedBy",
                otherStaff.email()))
        .then()
        .statusCode(204);
    assertThat(states()).containsExactly("PENDING");
    superAdminDecides(change, true).then().statusCode(200).body("state", equalTo("APPROVED"));
  }

  /** The setting that keeps the last word for the Super Admin counts here too. */
  @Test
  void theSuperAdminCanKeepTheLastWord() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('shared-entry.who-may-confirm', 2)");
    var answer = propose(practice, admin, NEW);
    answer.then().statusCode(200).body("change.state", equalTo("WAITS_FOR_SUPER_ADMIN"));
    var change = answer.jsonPath().getString("change.id");
    for (var approved : List.of(true, false)) {
      assertRefused(decide(staff, change, approved), 409, "only-filesacross-confirms");
    }
    // Their list says the same as the page of the practice.
    getIn(asSuperAdmin(), CHANGES + "waiting")
        .then()
        .body("changes.change.state", contains("WAITS_FOR_SUPER_ADMIN"));
    superAdminDecides(change, true).then().statusCode(200);
    assertThat(addressNow()).isEqualTo(NEW);
  }

  /** From that moment on, whether or not a job has written it down. */
  @Test
  void nobodyApprovesAfterTheTime() {
    var change = proposed(NEW);
    clock.forward(DAY.multipliedBy(3).minusMillis(1));
    assertThat(stateOf(own)).isEqualTo("ON_HOLD");
    clock.forward(Duration.ofMillis(1));
    assertThat(stateOf(own)).isEqualTo("WORKS");
    assertRefused(decide(staff, change, true), 409, "entry-change-decided");
    assertRefused(superAdminDecides(change, true), 409, "entry-change-decided");
    assertThat(states()).containsExactly("PENDING");
    work.runDue();
    assertThat(states()).containsExactly("TIMED_OUT");
    assertThat(historyOf(ENTRY)).contains("SHARED_ENTRY_CHANGE_TIMED_OUT" + JOB);
  }

  /** The time ends while somebody waits for the lock. */
  @Test
  void theTimeCanEndWhileSomebodyWaits() throws Exception {
    var change = proposed(NEW);
    clock.forward(DAY.multipliedBy(3).minusSeconds(1));
    var session = as(staff);
    var answer =
        helper.whileOneWaits(
            lockOfEntry(),
            () ->
                postIn(
                    session,
                    path(practice, "directory/changes/%s/decide".formatted(change)),
                    Map.of("approved", true, "pressedBy", staff.email())),
            () -> clock.forward(Duration.ofSeconds(1)));
    assertRefused(answer, 409, "entry-change-decided");
    assertThat(addressNow()).isEqualTo(address);
  }

  /** What an unchecked practice was told, nobody approves. Rejecting is always possible. */
  @Test
  void anApprovalNeedsACheckedPractice() {
    var change = proposed(NEW);
    helper.asAdministrator(
        "UPDATE core.practice SET phone = '0255501166' WHERE id = '%s'".formatted(practice.id()));
    assertRefused(decide(staff, change, true), 403, "practice-not-checked");
    assertRefused(superAdminDecides(change, true), 403, "practice-not-checked");
    assertRefused(propose(practice, admin, NEW), 403, "practice-not-checked");
    decide(staff, change, false).then().statusCode(200).body("change.state", equalTo("REJECTED"));
  }

  /** Emails to the new address came back from elsewhere, or the entry may be there twice. */
  @Test
  void whatChangedMeanwhileStopsTheApproval() {
    var change = proposed(NEW);
    helper.asAdministrator(TwoPractices.MARKED);
    assertRefused(decide(staff, change, true), 409, "entry-doubtful");
    helper.asAdministrator(TwoPractices.UNMARKED);
    helper.asAdministrator(
        "INSERT INTO transfers.stopped_mailbox VALUES ('%s', 'RETURNED')".formatted(NEW));
    assertRefused(decide(staff, change, true), 409, "entry-email-stopped");
    assertThat(addressNow()).isEqualTo(address);
  }

  // OWN

  /** In another window, with another role, with another account, and as the Super Admin. */
  @Test
  void whoProposedItNeverApproves() {
    var change = proposed(NEW);
    assertRefused(decide(admin, change, true), 409, "second-person-needed");
    assertRefused(decide(admin, change, false), 409, "second-person-needed");
    helper.asAdministrator(
        "UPDATE core.person SET role = 'STAFF' WHERE id = '%s'".formatted(admin.id()));
    assertRefused(decide(admin, change, true), 409, "second-person-needed");

    helper.asAdministrator("DELETE FROM core.session");
    helper.asAdministrator(
        "UPDATE core.person SET removed_at = now() WHERE id = '%s'".formatted(admin.id()));
    var again = addPerson(practice, admin.email(), "STAFF");
    assertRefused(decide(again, change, true), 409, "second-person-needed");
    getIn(as(again), path(practice, "directory/changes/waiting"))
        .then()
        .body("changes.own", contains(true));

    asSuperAdmin();
    helper.asAdministrator(
        "UPDATE core.person SET removed_at = now() WHERE id = '%s'".formatted(again.id()));
    helper.asAdministrator(
        "UPDATE core.person SET email = '%s' WHERE role = 'SUPER_ADMIN'".formatted(admin.email()));
    superAdmin = new Person(superAdmin.id(), admin.email(), null);
    var path = CHANGES + "%s/%s/decide".formatted(practice.id(), change);
    assertRefused(
        postIn(asSuperAdmin(), path, Map.of("approved", true, "pressedBy", admin.email())),
        409,
        "second-person-needed");
    assertThat(addressNow()).isEqualTo(address);
    assertThat(states()).containsExactly("PENDING");
    // To reject it is no word for the new address.
    postIn(asSuperAdmin(), path, Map.of("approved", false, "pressedBy", admin.email()))
        .then()
        .statusCode(200)
        .body("state", equalTo("REJECTED"));
  }

  private Person addPerson(Practice in, String email, String role) {
    var id = UUID.randomUUID();
    helper.asAdministrator(
        """
        INSERT INTO core.person (id, name, email, role, created_at, practice_id)
        VALUES ('%s', 'Invented Person %s', '%s', '%s', now(), '%s')\
        """
            .formatted(id, remember("" + id), email, role, in.id()));
    return new Person(id, email, null);
  }

  private static String approving(String change, String columns) {
    return """
    UPDATE transfers.address_change SET state = 'APPROVED', ended_at = proposed_at, %s
    WHERE id = '%s'\
    """
        .formatted(columns, change);
  }

  /** Whatever the application does. */
  @Test
  void theDatabaseLetsNobodyApproveTheirOwn() {
    var alone = proposed(NEW);
    assertThatThrownBy(() -> asApplication(practice, approving(alone, "new_mark = NULL")))
        .hasStackTraceContaining("address_change_approved_check");
    takeBack(admin, alone).then().statusCode(200);
    var theirs = otherHasOne();
    var change = proposed(NEW);
    for (var column : List.of("second_by", "second_by_platform")) {
      assertThatThrownBy(() ->
              asApplication(
                  practice,
                  approving(change, "second_at = proposed_at, %s = proposed_by".formatted(column))))
          .hasStackTraceContaining("Nobody approves what they proposed");
      // Nor are they the second person who rejects it: they take it back.
      assertThatThrownBy(() ->
              asApplication(
                  practice,
                  """
                  UPDATE transfers.address_change SET state = 'REJECTED', ended_at = proposed_at,
                    second_at = proposed_at, %s = proposed_by WHERE id = '%s'\
                  """
                      .formatted(column, change)))
          .hasStackTraceContaining("address_change_not_proposer_check");
    }
    assertThatThrownBy(() ->
            asApplication(
                practice,
                approving(
                    change, "second_at = proposed_at, second_by = '%s'".formatted(staff.id()))))
        .hasStackTraceContaining("The Super Admin must approve this too");
    assertThatThrownBy(() -> asApplication(practice, approving(change, "remind_at = remind_at")))
        .hasStackTraceContaining("permission denied");
    assertThat(states()).containsExactly("TAKEN_BACK", "PENDING");
    assertThat(stateOf(theirs)).isEqualTo("ON_HOLD");
  }

  /** Each proof is good for one change, of one practice, and only between its two addresses. */
  @Test
  void theDatabaseChangesAnAddressOnlyWithItsProof() {
    var set =
        "UPDATE transfers.directory_address SET address = '%s' WHERE entry_id = '" + ENTRY + "'";
    var refused = "replaced only by an approved change";
    assertThatThrownBy(() -> asApplication(practice, set.formatted(NEW)))
        .hasStackTraceContaining(refused);
    var change = proposed(NEW);
    assertThatThrownBy(() -> asApplication(practice, set.formatted(NEW)))
        .hasStackTraceContaining(refused);
    var approve =
        approving(change, "second_at = proposed_at, second_by = '%s'".formatted(staff.id()));
    // Another address than the one that was approved, and another practice than the one that did.
    assertThatThrownBy(() -> asApplication(practice, approve + ";" + set.formatted(NEWER)))
        .hasStackTraceContaining(refused);
    assertThatThrownBy(() -> asApplication(third, approve + ";" + set.formatted(NEW)))
        .hasStackTraceContaining(refused);
    decide(staff, change, true).then().statusCode(200);
    // It was used, for there and back.
    for (var email : List.of(address, NEW + ".au")) {
      assertThatThrownBy(() -> asApplication(practice, set.formatted(email)))
          .hasStackTraceContaining(refused);
    }
    reverse(change).then().statusCode(200);
    for (var email : List.of(NEW, NEWER)) {
      for (var by : List.of(practice, both.other())) {
        assertThatThrownBy(() -> asApplication(by, set.formatted(email)))
            .hasStackTraceContaining(refused);
      }
    }
    assertThat(addressNow()).isEqualTo(address);
  }

  @Test
  void theDatabaseKeepsWhatBecameOfAProposal() {
    var change = proposed(NEW);
    decide(staff, change, false).then().statusCode(200);
    var before = everything();
    for (var set :
        List.of(
            "state = 'PENDING', ended_at = NULL",
            "state = 'TAKEN_BACK'",
            "ended_at = decide_by",
            "second_by = NULL, second_at = NULL",
            "reminded_at = now()")) {
      assertThatThrownBy(
              () -> asApplication(practice, "UPDATE transfers.address_change SET " + set))
          .hasStackTraceContaining("What became of a proposal cannot change");
    }
    assertThatThrownBy(() -> asApplication(practice, "DELETE FROM transfers.address_change"))
        .hasStackTraceContaining("permission denied");
    assertThat(everything()).isEqualTo(before);
  }

  // REJECT

  /** How a proposal can end without an effect. */
  private enum End {
    REJECTED,
    REJECTED_BY_SUPER_ADMIN,
    TAKEN_BACK,
    TIMED_OUT
  }

  private void end(String change, End how) {
    switch (how) {
      case REJECTED -> decide(staff, change, false).then().statusCode(200);
      case REJECTED_BY_SUPER_ADMIN -> superAdminDecides(change, false).then().statusCode(200);
      case TAKEN_BACK -> takeBack(admin, change).then().statusCode(200);
      case TIMED_OUT -> clock.stopAt(moment("decide_by"));
    }
  }

  private Instant moment(String column) {
    return OffsetDateTime.parse(
            one(
                "SELECT to_char(max(%s) AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US\"Z\"')"
                        .formatted(column)
                    + " FROM transfers.address_change"))
        .toInstant();
  }

  private Instant endOf(Opened opened) {
    return OffsetDateTime.parse(
            one(
                "SELECT to_char(expires_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US\"Z\"')"
                    + " FROM core.access_grant WHERE id = '%s'".formatted(opened.link())))
        .toInstant();
  }

  /** The same link and browser go on, and live longer by exactly that time. */
  @ParameterizedTest
  @EnumSource(End.class)
  void withoutAnEffectEverythingGoesOn(End how) {
    asSuperAdmin();
    var theirs = otherHasOne();
    var stored = endOf(theirs);
    var before = clock.instant();
    var change = proposed(NEW);
    if (how != End.TIMED_OUT) {
      clock.forward(Duration.ofHours(30));
    }
    for (var each : List.of(own, theirs)) {
      assertThat(stateOf(each)).isEqualTo("ON_HOLD");
    }
    end(change, how);
    var held = Duration.between(before, clock.instant());
    assertThat(held).isEqualTo(how == End.TIMED_OUT ? DAY.multipliedBy(3) : Duration.ofHours(30));
    for (var each : List.of(own, theirs)) {
      // The visit had ended by itself, but the browser is still remembered.
      var answer = each.reopen();
      answer.then().body("state", equalTo("WORKS"));
      answer.getCookies().forEach((name, value) -> each.cookies().put(name, remember(value)));
      assertThat(look(each)).isEqualTo(200);
      assertThat(page(practice, staff, own).getString("sent.addressNews")).isNull();
    }
    assertThat(addressNow()).isEqualTo(address);
    // Worked out each time, and never written.
    assertThat(endOf(theirs)).isEqualTo(stored);
    work.runDue();
    assertThat(states()).hasSize(1).doesNotContain("PENDING", "APPROVED");
    clock.stopAt(stored.plus(held).minusMillis(1));
    assertThat(stateOf(theirs)).isEqualTo("WORKS");
    clock.stopAt(stored.plus(held));
    assertThat(stateOf(theirs)).isEqualTo("EXPIRED");
    // Nobody hears of it.
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
  }

  /** The very same visit, which was only waiting. */
  @Test
  void aShortHoldInterruptsAVisitOnly() {
    var change = proposed(NEW);
    clock.forward(Duration.ofMinutes(10));
    assertThat(look(own)).isEqualTo(401);
    work.runDue();
    takeBack(admin, change).then().statusCode(200);
    takeBack(admin, change).then().statusCode(200).body("change.state", equalTo("TAKEN_BACK"));
    assertThat(look(own)).isEqualTo(200);
    work.runDue();
    assertThat(historyOf(own.request()))
        .filteredOn(line -> line.startsWith("ADDRESS"))
        .containsExactly("ADDRESS_ON_HOLD" + JOB, "ADDRESS_HOLD_ENDED" + JOB);
  }

  /** One that was over before stays over, and one whose time runs out in the hold does not. */
  @Test
  void onlyWhatWasStillGoodLivesLonger() {
    var end = endOf(own);
    clock.stopAt(end);
    assertThat(stateOf(own)).isEqualTo("EXPIRED");
    var change = proposed(NEW);
    clock.forward(DAY);
    takeBack(admin, change).then().statusCode(200);
    assertThat(stateOf(own)).isEqualTo("EXPIRED");
    // The end itself stays too. A hold after it could never bring the link back, only move the end.
    var same =
        """
        SELECT count(*) FROM core.access_grant WHERE id = '%s'
          AND core.end_with_stops(made_at, expires_at, '%s'::timestamptz, basis) = expires_at\
        """
            .formatted(own.link(), clock.instant());
    assertThat(numberFor(PracticeScope.of(practice.id()), same)).isOne();
    clock.stopAt(end.plus(Duration.ofMillis(1)));
    assertThat(stateOf(own)).isEqualTo("EXPIRED");
  }

  @Test
  void twoHoldsCountTogetherAndTheTimeCanRunOutInOne() {
    var end = endOf(own);
    var change = proposed(NEW);
    clock.forward(DAY);
    takeBack(admin, change).then().statusCode(200);
    clock.stopAt(end.plus(Duration.ofHours(23)));
    var second = proposed(NEW);
    clock.forward(DAY.multipliedBy(2));
    assertThat(stateOf(own)).isEqualTo("ON_HOLD");
    takeBack(admin, second).then().statusCode(200);
    assertThat(stateOf(own)).isEqualTo("WORKS");
    clock.stopAt(end.plus(DAY.multipliedBy(3)).minusMillis(1));
    assertThat(stateOf(own)).isEqualTo("WORKS");
    clock.stopAt(end.plus(DAY.multipliedBy(3)));
    assertThat(stateOf(own)).isEqualTo("EXPIRED");
    // One that begins afterwards brings nothing back.
    var third = proposed(NEW);
    clock.forward(DAY);
    takeBack(admin, third).then().statusCode(200);
    assertThat(stateOf(own)).isEqualTo("EXPIRED");
  }

  /** A moment that is in both counts once. */
  @Test
  void aHoldAndASuspensionThatOverlapCountOnce() {
    asSuperAdmin();
    var theirs = otherHasOne();
    var end = endOf(theirs);
    var change = proposed(NEW);
    clock.forward(DAY);
    suspend(both.other());
    clock.forward(DAY);
    takeBack(admin, change).then().statusCode(200);
    clock.forward(DAY);
    endSuspension();
    // Three days in all, and not four.
    clock.stopAt(end.plus(DAY.multipliedBy(3)).minusMillis(1));
    assertThat(stateOf(theirs)).isEqualTo("WORKS");
    clock.stopAt(end.plus(DAY.multipliedBy(3)));
    assertThat(stateOf(theirs)).isEqualTo("EXPIRED");
  }

  private void suspend(Practice which) {
    postIn(asSuperAdmin(), path(which, "suspend"), Map.of("reason", "Invented"))
        .then()
        .statusCode(200);
  }

  private void endSuspension() {
    var stop =
        one("SELECT id FROM core.practice_stop WHERE kind = 'SUSPENDED' AND ended_at IS NULL");
    var which = one("SELECT practice_id FROM core.practice_stop WHERE id = '%s'".formatted(stop));
    postIn(
            asSuperAdmin(),
            "/api/staff/practices/%s/suspend/end".formatted(which),
            Map.of("stop", stop, "resetsDone", true))
        .then()
        .statusCode(200);
  }

  /** Nobody of it can decide now, and others wait for it. */
  @Test
  void aSuspensionEndsTheProposalsOfThePractice() {
    var theirs = otherHasOne();
    proposed(NEW);
    clock.forward(Duration.ofHours(1));
    suspend(practice);
    assertThat(states()).containsExactly("CANCELLED");
    assertThat(historyOf(ENTRY)).contains("SHARED_ENTRY_CHANGE_CANCELLED PERSON {}");
    assertThat(stateOf(theirs)).isEqualTo("WORKS");
    assertThat(addressNow()).isEqualTo(address);
    propose(both.other(), otherStaff, NEWER).then().statusCode(200);
  }

  /** The time that it held others up still counts, and nothing says whose proposal it was. */
  @Test
  void aHoldOutlivesThePracticeThatProposedIt() {
    var theirs = otherHasOne();
    var end = endOf(theirs);
    proposed(NEW);
    clock.forward(DAY);
    practices.takeBackAddress(ENTRY);
    helper.asAdministrator("DELETE FROM transfers.address_change");
    assertThat(helper.asAdministrator("SELECT to_jsonb(h)::text FROM transfers.past_hold h"))
        .hasSize(1)
        .first()
        .asString()
        .doesNotContain(practice.id().toString(), admin.id().toString());
    clock.stopAt(end.plus(DAY).minusMillis(1));
    assertThat(stateOf(theirs)).isEqualTo("WORKS");
    clock.stopAt(end.plus(DAY));
    assertThat(stateOf(theirs)).isEqualTo("EXPIRED");
  }

  /** Only for the practice that proposed it, and only by whoever did. */
  @Test
  void onlyTheProposerTakesItBack() {
    var change = proposed(NEW);
    assertRefused(takeBack(staff, change), 409, "not-the-proposer");
    assertRefused(
        postIn(
            as(otherStaff),
            path(both.other(), "directory/changes/%s/take-back".formatted(change)),
            Map.of("pressedBy", otherStaff.email())),
        404,
        "not-found");
    assertRefused(
        postIn(
            as(otherStaff),
            path(both.other(), "directory/changes/%s/decide".formatted(change)),
            Map.of("approved", true, "pressedBy", otherStaff.email())),
        404,
        "not-found");
    // An old page of somebody who was signed in before.
    assertRefused(
        postIn(
            as(staff),
            path(practice, "directory/changes/%s/decide".formatted(change)),
            Map.of("approved", true, "pressedBy", admin.email())),
        404,
        "not-found");
    assertThat(states()).containsExactly("PENDING");
  }

  // REMIND

  private List<String> waitingEmails() {
    return helper.asAdministrator(
        "SELECT template FROM core.email WHERE state = 'WAITING' ORDER BY template");
  }

  private String inbox() {
    return one(
        "SELECT address FROM core.reply_inbox WHERE state = 'CONFIRMED' AND practice_id = '%s'"
            .formatted(practice.id()));
  }

  /** Once, to whoever can decide, and without a word about which address or whose it is. */
  @Test
  void whoCanDecideIsRemindedOnce() {
    asSuperAdmin();
    proposed(NEW);
    clock.forward(DAY.minusMillis(1));
    work.runDue();
    assertThat(waitingEmails()).isEmpty();
    clock.forward(Duration.ofMillis(1));
    work.runDue();
    work.runDue();
    assertThat(waitingEmails()).containsExactly("CHANGE_WAITS", "CHANGE_WAITS_FOR_SUPER_ADMIN");
    emails.sendDue();
    assertThat(SentEmails.all())
        .extracting(EmailSender.Email::to)
        .containsExactlyInAnyOrder(inbox(), SignInHelper.EMAIL);
    for (var email : SentEmails.all()) {
      assertThat(email.subject() + email.text())
          .doesNotContain(NEW, address, CLINIC.name(), practice.name(), admin.id().toString());
    }
    clock.forward(DAY);
    work.runDue();
    assertThat(waitingEmails()).isEmpty();
  }

  /** The practice has done its part, so only the Super Admin is asked. */
  @Test
  void onceSecondedOnlyTheSuperAdminIsReminded() {
    asSuperAdmin();
    otherHasOne();
    var change = proposed(NEW);
    decide(staff, change, true).then().statusCode(200);
    clock.forward(DAY);
    work.runDue();
    assertThat(waitingEmails()).containsExactly("CHANGE_WAITS_FOR_SUPER_ADMIN");
    // Decided before it left.
    superAdminDecides(change, false).then().statusCode(200);
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
  }

  /** Both were in the outbox when the second person approved it. */
  @Test
  void aReminderThatWaitsDoesNotLeaveOnceSeconded() {
    asSuperAdmin();
    otherHasOne();
    var change = proposed(NEW);
    clock.forward(DAY);
    work.runDue();
    assertThat(waitingEmails()).containsExactly("CHANGE_WAITS", "CHANGE_WAITS_FOR_SUPER_ADMIN");
    decide(staff, change, true).then().statusCode(200);
    emails.sendDue();
    assertThat(SentEmails.all())
        .extracting(EmailSender.Email::to)
        .containsExactly(SignInHelper.EMAIL);
  }

  /** Nobody of the practice can decide then, so nobody there is asked. */
  @Test
  void onlyTheSuperAdminIsRemindedWhenOnlyTheyDecide() {
    asSuperAdmin();
    helper.asAdministrator("INSERT INTO core.setting VALUES ('shared-entry.who-may-confirm', 2)");
    propose(practice, admin, NEW).then().statusCode(200);
    clock.forward(DAY);
    work.runDue();
    assertThat(waitingEmails()).containsExactly("CHANGE_WAITS_FOR_SUPER_ADMIN");
  }

  /** The job ran only after the end. */
  @Test
  void nobodyIsRemindedOfWhatIsOver() {
    asSuperAdmin();
    var change = proposed(NEW);
    clock.forward(DAY.multipliedBy(4));
    work.runDue();
    assertThat(waitingEmails()).isEmpty();
    assertThat(states()).containsExactly("TIMED_OUT");
    // It held nothing up for longer than it said.
    assertThat(moment("ended_at")).isEqualTo(moment("decide_by"));
    assertRefused(decide(staff, change, true), 409, "entry-change-decided");
  }

  // REVERSE

  /** A, B, A: nothing that went to either of them before comes back to life. */
  @Test
  void aReversalBringsNothingBackToLife() {
    var theirs = otherHasOne();
    var first = markNow();
    var change = proposed(NEW);
    superAdminDecides(change, true).then().statusCode(200);
    var second = markNow();
    var toWrong = sentAgain(NEW);
    assertThat(stateOf(toWrong)).isEqualTo("WORKS");
    getIn(asSuperAdmin(), CHANGES + "ended")
        .then()
        .body("changes.requests", contains(1))
        .body("changes.practices", contains(1));

    for (var time = 0; time < 2; time++) {
      reverse(change).then().statusCode(200).body("state", equalTo("REVERSED"));
    }
    assertThat(addressNow()).isEqualTo(address);
    assertThat(List.of(first, second)).doesNotContain(markNow());
    work.runDue();
    for (var each : List.of(theirs, toWrong)) {
      assertDead(each);
    }
    assertDead(own);
    assertThat(historyOf(ENTRY)).last().isEqualTo("SHARED_ENTRY_CHANGE_REVERSED PERSON {}");
    // How many went to the wrong address is still said.
    getIn(asSuperAdmin(), CHANGES + "ended")
        .then()
        .body("changes.change.state", contains("REVERSED"))
        .body("changes.requests", contains(1))
        .body("changes.practices", contains(1));
    assertThat(
            helper.asAdministrator(
                "SELECT kind || ' ' || mark FROM core.outside_entry ORDER BY number"))
        .containsExactly("ADDRESS_REPLACED " + first, "ADDRESS_REVERSED " + second);
    // The news to the old address hadn't left, and is wrong now.
    assertThat(count("core.email WHERE template = 'ADDRESS_REPLACED' AND state = 'WAITING'"))
        .isEqualTo("0");
    // It can be replaced again, and that is another proof. But two people of the practice were
    // wrong
    // once, and the others still wait for the old address, whose earlier links are dead.
    var again = proposed(NEW);
    decide(staff, again, true)
        .then()
        .statusCode(200)
        .body("change.state", equalTo("WAITS_FOR_SUPER_ADMIN"));
    assertThat(addressNow()).isEqualTo(address);
    superAdminDecides(again, true).then().statusCode(200).body("state", equalTo("APPROVED"));
    assertThat(addressNow()).isEqualTo(NEW);
  }

  /** The Old Practice refused the first one, so its Request can go to the address of now. */
  private Opened sentAgain(String to) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET status = 'REFUSED' WHERE id = '%s'\
        """
            .formatted(own.request()));
    sendAgain(to).then().statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    SentEmails.clear();
    emails.sendDue();
    var email =
        SentEmails.all().stream().filter(one -> one.to().equals(to)).findFirst().orElseThrow();
    var link =
        one(
            """
            SELECT id FROM core.access_grant WHERE subject_id = '%s' AND purpose = 'UPLOAD'
              AND ended_at IS NULL\
            """
                .formatted(own.request()));
    var opened =
        new Opened(
            CLINIC, own.request(), remember(SentEmails.tokenIn(email)), link, new HashMap<>());
    requests.enter(opened);
    return opened;
  }

  private Response sendAgain(String to) {
    return postIn(
        as(staff),
        path(practice, "requests/%s/send-again".formatted(own.request())),
        Map.of(
            "pressedBy",
            staff.email(),
            "address",
            to,
            "urgent",
            false,
            "version",
            page().getInt("sending.version")));
  }

  /** What was wrong with the earlier address is still wrong. */
  @ParameterizedTest
  @EnumSource(
      value = EmailReports.Kind.class,
      names = {"RETURNED", "COMPLAINT"})
  void aReversalKeepsTheProblem(EmailReports.Kind kind) {
    report(own.request(), "REQUEST", kind);
    var change = proposed(NEW, "STOPPED");
    decide(staff, change, true).then().statusCode(200).body("change.state", equalTo("APPROVED"));
    reverse(change).then().statusCode(200);
    assertThat(
            one(
                "SELECT problem FROM transfers.directory_address WHERE entry_id = '%s'"
                    .formatted(ENTRY)))
        .isEqualTo(kind.name());
    getIn(as(staff), path(practice, "directory/entries/" + ENTRY))
        .then()
        .body("address", equalTo("STOPPED"));
  }

  private Response reverse(Practice of, String change) {
    return postIn(
        asSuperAdmin(),
        CHANGES + "%s/%s/reverse".formatted(of.id(), change),
        Map.of("pressedBy", SignInHelper.EMAIL));
  }

  /** By another practice, and approved by the Super Admin alone. */
  private String replacedByThird(String email) {
    var change = proposedByThird(email);
    approvedForThird(change).then().statusCode(200).body("state", equalTo("APPROVED"));
    assertThat(addressNow()).isEqualTo(email);
    return change;
  }

  private String proposedByThird(String email) {
    var answer = propose(third, thirdStaff, email);
    answer.then().statusCode(200).body("change.state", equalTo("WAITING"));
    return answer.jsonPath().getString("change.id");
  }

  private Response approvedForThird(String change) {
    return postIn(
        asSuperAdmin(),
        CHANGES + "%s/%s/decide".formatted(third.id(), change),
        Map.of("approved", true, "pressedBy", SignInHelper.EMAIL));
  }

  /** A, B, C and back again. Each change is by another practice, and nothing comes back to life. */
  @Test
  void severalAreReversedOneAfterTheOther() {
    var first = replaced(NEW);
    var toSecond = sentAgain(NEW);
    var second = replacedByThird(NEWER);
    var dead = List.of(own, toSecond);
    dead.forEach(AddressChangeTest::assertDead);
    assertRefused(reverse(first), 409, "entry-change-not-last");
    assertRefused(reverse(UUID.randomUUID().toString()), 404, "not-found");
    // The database says the same.
    assertThatThrownBy(() -> asApplication(practice, reversing(first)))
        .hasStackTraceContaining("replaced only by an approved change");
    assertThat(addressNow()).isEqualTo(NEWER);

    reverse(third, second).then().statusCode(200).body("state", equalTo("REVERSED"));
    assertThat(addressNow()).isEqualTo(NEW);
    dead.forEach(AddressChangeTest::assertDead);
    // Another change after it, which was wrong too, by the first practice again.
    var again = proposed(NEWER);
    superAdminDecides(again, true).then().statusCode(200);
    assertRefused(reverse(first), 409, "entry-change-not-last");
    reverse(again).then().statusCode(200);

    reverse(first).then().statusCode(200).body("state", equalTo("REVERSED"));
    assertThat(addressNow()).isEqualTo(address);
    dead.forEach(AddressChangeTest::assertDead);
    work.runDue();
    dead.forEach(AddressChangeTest::assertDead);
    // Each mark was there once.
    assertThat(
            one(
                """
                SELECT count(*) || ' ' || count(DISTINCT m) FROM transfers.address_change,
                  unnest(ARRAY[new_mark, restored_mark]) m\
                """))
        .isEqualTo("6 6");
    // Each is used up.
    for (var used : List.of(first, again)) {
      reverse(used).then().statusCode(200).body("state", equalTo("REVERSED"));
      assertThatThrownBy(() -> asApplication(practice, setting(NEW)))
          .hasStackTraceContaining("replaced only by an approved change");
    }
    assertThat(addressNow()).isEqualTo(address);
  }

  private static String setting(String email) {
    return "UPDATE transfers.directory_address SET address = '%s' WHERE entry_id = '%s'"
        .formatted(email, ENTRY);
  }

  /** What the program does, without its questions. */
  private String reversing(String change) {
    return """
    UPDATE transfers.address_change SET reversed_by = gen_random_uuid(), reversed_at = '%s'
    WHERE id = '%s'; %s\
    """
        .formatted(clock.instant(), change, setting(address));
  }

  /** What waits for the same entry when the Super Admin finds out. */
  private enum Beside {
    OF_THE_PRACTICE,
    OF_ANOTHER,
    SECONDED,
    ITS_TIME_IS_OVER
  }

  /** So that nobody keeps a wrong address by proposing another one. */
  @ParameterizedTest
  @EnumSource(Beside.class)
  void aProposalNeverStopsAReversal(Beside beside) {
    var wrong = replaced(NEW);
    clock.forward(Duration.ofMinutes(1));
    var isOfThird = beside == Beside.OF_ANOTHER || beside == Beside.ITS_TIME_IS_OVER;
    String waits;
    if (isOfThird) {
      waits = proposedByThird(NEWER);
    } else {
      if (beside == Beside.SECONDED) {
        sentAgain(NEW);
        helper.asAdministrator(
            """
            SET LOCAL session_replication_role = replica;
            UPDATE transfers.request SET practice_id = '%s' WHERE id = '%s'\
            """
                .formatted(third.id(), own.request()));
      }
      waits = proposed(NEWER);
      if (beside == Beside.SECONDED) {
        decide(staff, waits, true)
            .then()
            .statusCode(200)
            .body("change.state", equalTo("WAITS_FOR_SUPER_ADMIN"));
      }
    }
    clock.forward(beside == Beside.ITS_TIME_IS_OVER ? DAY.multipliedBy(3) : Duration.ofHours(1));
    reverse(wrong).then().statusCode(200).body("state", equalTo("REVERSED"));
    assertThat(addressNow()).isEqualTo(address);

    var isOver = beside == Beside.ITS_TIME_IS_OVER;
    var event = isOver ? "TIMED_OUT" + JOB : "REJECTED PERSON {}";
    assertThat(one("SELECT state FROM transfers.address_change WHERE id = '%s'".formatted(waits)))
        .isEqualTo(isOver ? "TIMED_OUT" : "REJECTED");
    // In the History of the practice that proposed it.
    assertThat(
            helper.asAdministrator(
                """
                SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
                WHERE practice_id = '%s' AND type ~ 'CHANGE_(REJECTED|TIMED_OUT)'\
                """
                    .formatted((isOfThird ? third : practice).id())))
        .containsExactly("SHARED_ENTRY_CHANGE_" + event);
    var page =
        getIn(
            as(isOfThird ? thirdStaff : staff),
            path(isOfThird ? third : practice, "directory/entries/" + ENTRY));
    page.then()
        .statusCode(200)
        .body("address", equalTo("CONFIRMED"))
        .body("changeProposed", equalTo(false));
    if (isOfThird) {
      page.then()
          .body("change.state", equalTo(isOver ? "TIMED_OUT" : "REJECTED"))
          .body("change.decidedBySuperAdmin", equalTo(!isOver));
      assertRefused(approvedForThird(waits), 409, "entry-change-decided");
    } else {
      assertRefused(superAdminDecides(waits, true), 409, "entry-change-decided");
    }
    // Nobody is reminded of it, and nothing is on hold.
    clock.forward(DAY);
    work.runDue();
    assertThat(waitingEmails()).isEmpty();
    assertThat(addressNow()).isEqualTo(address);
  }

  /** The other practice isn't held, so its decision finds out only when it has the entry. */
  @Test
  void whoDecidesBesideAReversalHearsThatItIsOver() throws Exception {
    var wrong = replaced(NEW);
    var waits = proposedByThird(NEWER);
    var session = asSuperAdmin();
    var pressed = Map.of("pressedBy", SignInHelper.EMAIL);
    var answers =
        helper.whileLocked(
            lockOfEntry(),
            () ->
                postIn(session, CHANGES + "%s/%s/reverse".formatted(practice.id(), wrong), pressed),
            () ->
                postIn(
                    session,
                    CHANGES + "%s/%s/decide".formatted(third.id(), waits),
                    Map.of("approved", true, "pressedBy", SignInHelper.EMAIL)));
    answers.getFirst().get().then().statusCode(200);
    assertRefused(answers.getLast().get(), 409, "entry-change-decided");
    assertThat(addressNow()).isEqualTo(address);
  }

  // Who must approve again (1)

  /** The mark of its Request is another one, and only the address is the same. */
  @Test
  void whoWaitsForTheSameAddressWithAnEarlierMarkStillCounts() {
    var theirs = otherHasOne();
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET sent_mark = gen_random_uuid() WHERE id = '%s'\
        """
            .formatted(theirs.request()));
    var change = proposed(NEW);
    getIn(asSuperAdmin(), CHANGES + "waiting")
        .then()
        .body("changes.requests", contains(2))
        .body("changes.practices", contains(2));
    assertNeedsTheSuperAdmin(change);
  }

  /** Two changes in a row: whoever has sent nothing since the first one waits all the same. */
  @ParameterizedTest
  @EnumSource(
      value = Status.class,
      names = {"OPENED", "REFUSED"})
  void whoNeverSentItAgainStillCounts(Status status) {
    var theirs = otherHasOne();
    superAdminDecides(proposed(NEW), true).then().statusCode(200);
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET status = '%s' WHERE id = '%s'\
        """
            .formatted(status, theirs.request()));
    clock.forward(Duration.ofMinutes(1));
    var second = proposed(NEWER);
    getIn(asSuperAdmin(), CHANGES + "waiting")
        .then()
        .body("changes.requests", contains(2))
        .body("changes.practices", contains(2));
    assertNeedsTheSuperAdmin(second);
  }

  /** Nobody else waits for anything, but two people of a practice were wrong about it once. */
  @Test
  void afterAReversalTwoPeopleAreNeverEnough() {
    reverse(replaced(NEW)).then().statusCode(200);
    helper.asAdministrator("DELETE FROM core.history");
    assertNeedsTheSuperAdmin(proposed(NEWER));
  }

  private void assertNeedsTheSuperAdmin(String change) {
    var before = addressNow();
    assertThatThrownBy(() ->
            asApplication(
                practice,
                approving(
                    change, "second_at = proposed_at, second_by = '%s'".formatted(staff.id()))))
        .hasStackTraceContaining("The Super Admin must approve this too");
    decide(staff, change, true)
        .then()
        .statusCode(200)
        .body("change.state", equalTo("WAITS_FOR_SUPER_ADMIN"));
    assertThat(addressNow()).isEqualTo(before);
  }

  // A report that comes after the replacement (4)

  /** The mailbox is stopped for other entries too, and comes back as that. */
  @ParameterizedTest
  @EnumSource(
      value = EmailReports.Kind.class,
      names = {"RETURNED", "COMPLAINT"})
  void aLateReportIsRemembered(EmailReports.Kind kind) {
    var change = replaced(NEW);
    report(own.request(), "REQUEST", kind);
    assertThat(helper.asAdministrator("SELECT address || problem FROM transfers.stopped_mailbox"))
        .containsExactly(address + kind);
    // The new one stays as it is.
    assertThat(count("transfers.directory_address WHERE problem IS NOT NULL")).isEqualTo("0");
    // A restored database must know that mailbox as stopped.
    assertThat(count("core.outside_entry WHERE kind = 'ADDRESS_STOPPED'")).isEqualTo("1");
    assertRefused(propose(practice, admin, address), 409, "entry-email-stopped");
    var there = "directory/entries/%s/calls".formatted(both.other().directoryEntry());
    assertRefused(
        postIn(as(staff), path(practice, there), form(staff, address)), 409, "entry-email-stopped");
    reverse(change).then().statusCode(200);
    assertThat(
            one(
                "SELECT problem FROM transfers.directory_address WHERE entry_id = '%s'"
                    .formatted(ENTRY)))
        .isEqualTo(kind.name());
    getIn(as(staff), path(practice, "directory/entries/" + ENTRY))
        .then()
        .body("address", equalTo("STOPPED"));
  }

  @Test
  void theDatabaseRemembersAMailboxOnlyForAReport() {
    otherHasOne();
    replacedByThird(NEW);
    var remembering = "DO $$ BEGIN PERFORM transfers.remember_late_report('%s', '%s'); END $$";
    var refused = "only for a report about an email of this practice";
    assertThatThrownBy(() -> asApplication(practice, remembering.formatted(address, "RETURNED")))
        .hasStackTraceContaining(refused);
    helper.asAdministrator(
        "UPDATE core.email SET report = 'RETURNED' WHERE about_id = '%s' AND template = 'REQUEST'"
            .formatted(own.request()));
    // Another practice, another address, and another report.
    assertThatThrownBy(
            () -> asApplication(both.other(), remembering.formatted(address, "RETURNED")))
        .hasStackTraceContaining(refused);
    assertThatThrownBy(() -> asApplication(practice, remembering.formatted(NEW, "RETURNED")))
        .hasStackTraceContaining(refused);
    assertThatThrownBy(() -> asApplication(practice, remembering.formatted(address, "COMPLAINT")))
        .hasStackTraceContaining(refused);
    assertThat(count("transfers.stopped_mailbox")).isEqualTo("0");
    asApplication(practice, remembering.formatted(address, "RETURNED"));
    assertThat(count("transfers.stopped_mailbox")).isEqualTo("1");
  }

  // An email that comes back while a change waits (K2)

  /** The proof stays good, because the mark does. */
  @Test
  void aReportDuringTheProposalSpoilsNothing() {
    var mark = markNow();
    var change = proposed(NEW);
    report(own.request(), "REQUEST", EmailReports.Kind.RETURNED);
    assertThat(markNow()).isEqualTo(mark);
    report(own.request(), "REQUEST", EmailReports.Kind.COMPLAINT);
    assertThat(
            one(
                "SELECT problem FROM transfers.directory_address WHERE entry_id = '%s'"
                    .formatted(ENTRY)))
        .isEqualTo("COMPLAINT");
    decide(staff, change, true).then().statusCode(200).body("address", equalTo("CONFIRMED"));
    assertThat(one("SELECT problem FROM transfers.stopped_mailbox")).isEqualTo("COMPLAINT");
  }

  // OTHER_PRACTICE

  /** Every answer, email and line of the History of the others, in each state of it. */
  @Test
  void nobodyElseLearnsWhoProposedIt() {
    var theirs = otherHasOne();
    addNote("before the change");
    var before = clock.instant();
    clock.forward(Duration.ofMinutes(7));
    var change = proposed(NEW);
    clock.forward(Duration.ofMinutes(4));
    work.runDue();
    // Staff can still write down what they hear while everything is on hold.
    addNote("during the hold");
    assertThat(notes()).hasSize(2);
    assertNothingElseIsKnown(theirs, change, true, before);
    decide(staff, change, true).then().statusCode(200);
    assertNothingElseIsKnown(theirs, change, true, before);
    superAdminDecides(change, true).then().statusCode(200);
    clock.forward(Duration.ofMinutes(4));
    work.runDue();
    // Before the reversal, because it removes the one to the old address.
    emails.sendDue();
    assertThat(SentEmails.all()).extracting(EmailSender.Email::to).containsExactly(address);
    assertNothingElseIsKnown(theirs, change, false, before);
    reverse(change).then().statusCode(200);
    work.runDue();
    assertNothingElseIsKnown(theirs, change, true, before);
  }

  private void assertNothingElseIsKnown(
      Opened theirs, String change, boolean isAddressSecret, Instant before) {
    var known = new HashMap<String, String>();
    for (var who : List.of(otherStaff, thirdStaff)) {
      var of = who == otherStaff ? both.other() : third;
      var session = as(who);
      for (var what :
          List.of(
              "directory/entries/" + ENTRY,
              "directory/calls/waiting",
              "directory/changes/waiting",
              "requests/open",
              "requests/open/mark")) {
        known.put(of.name() + what, getIn(session, path(of, what)).asString());
      }
      known.put(
          of.name() + "search",
          postIn(session, path(of, "directory/search"), Map.of("text", "Middle Street"))
              .asString());
      known.put(
          of.name() + "list",
          postIn(session, path(of, "requests/list"), Map.of("list", "OPEN")).asString());
      var form = form(who, addressNow(), remember("x@middle.example"));
      form.put(
          "details",
          Map.of(
              "called",
              true,
              "listing",
              "https://listing.example/elsewhere",
              "email",
              "x@middle.example"));
      known.put(of.name() + "proposal", propose(of, who, form).asString());
    }
    known.put("page", page(both.other(), otherStaff, theirs).prettify());
    known.put("link", theirs.reopen().asString());
    known.put(
        "rows",
        String.join(
            "\n",
            helper.asAdministrator(
                """
                SELECT t::text FROM core.history t WHERE practice_id <> '%1$s'
                  AND practice_id IS NOT NULL
                UNION ALL SELECT t::text FROM core.email t WHERE practice_id <> '%1$s'
                UNION ALL SELECT t::text FROM transfers.request t WHERE practice_id <> '%1$s'\
                """
                    .formatted(practice.id()))));
    // The emails that left, whoever they went to.
    known.put(
        "emails",
        String.join(
            "\n", SentEmails.all().stream().map(one -> one.subject() + one.text()).toList()));
    var secrets =
        new ArrayList<>(
            List.of(
                practice.id().toString(),
                practice.name(),
                admin.id().toString(),
                admin.email(),
                staff.id().toString(),
                staff.email(),
                change,
                NOTE,
                LISTING));
    if (isAddressSecret) {
      secrets.add(NEW);
    }
    // Nobody was written to yet in some of the states.
    known.forEach((what, text) ->
        assertThat(what.equals("emails") ? "-" + text : text)
            .as(what)
            .isNotEmpty()
            .doesNotContain(secrets.toArray(String[]::new)));
    // The old address never hears which one took its place, also when the pages show that.
    assertThat(known.get("emails")).doesNotContain(NEW.split("@")[0]);
    // When it began is in no answer and no row: the History has the moment of the job, which runs
    // once a minute. That is all that is guaranteed. Whoever looks at the page again and again
    // still sees, to that minute, when it began and ended.
    var began = before.plus(Duration.ofMinutes(7)).toString().substring(0, 16);
    known.forEach(
        (what, text) -> assertThat(text.replace(' ', 'T')).as(what).doesNotContain(began));
    // The proposals above were refused, or belong to the others.
    helper.asAdministrator(
        "DELETE FROM transfers.address_change WHERE practice_id <> '%s'".formatted(practice.id()));
    helper.asAdministrator("TRUNCATE transfers.past_hold");
  }

  /** The Super Admin who helps a practice is not one of its people. */
  @Test
  void whoHelpsAPracticeCannotReachIt() {
    var change = proposed(NEW);
    var session = asSuperAdmin();
    var entry = startHelping(session, practice.id());
    var decision = Map.of("approved", true, "pressedBy", SignInHelper.EMAIL);
    var ofPractice = path(practice, "directory/changes/");
    var ofAll = CHANGES + "%s/%s/".formatted(practice.id(), change);
    for (var answer :
        List.of(
            callHelping(session, entry, "GET", ofPractice + "waiting", null),
            callHelping(session, entry, "POST", ofPractice + change + "/decide", decision),
            callHelping(session, entry, "GET", CHANGES + "waiting", null),
            callHelping(session, entry, "POST", ofAll + "decide", decision))) {
      assertThat(answer.statusCode()).isIn(403, 404);
      assertThat(answer.asString()).doesNotContain(NEW, change);
    }
    assertThat(states()).containsExactly("PENDING");
  }

  private static final String NOTE = "They said that the desk moved upstairs";

  /** Staff of the practice that proposes write it on their own Request. */
  private void addNote(String when) {
    postIn(
            as(staff),
            path(practice, "requests/%s/notes".formatted(own.request())),
            Map.of(
                "pressedBy", staff.email(), "text", NOTE + " " + when, "press", UUID.randomUUID()))
        .then()
        .statusCode(204);
  }

  private List<String> notes() {
    return helper.asAdministrator(
        "SELECT text FROM transfers.request_note WHERE request_id = '%s'".formatted(own.request()));
  }

  // RACE_SEND

  private void refused() {
    clock.forward(Duration.ofSeconds(1));
    own.post("/answer", Map.of("kind", "CANNOT_SEND", "press", UUID.randomUUID()))
        .then()
        .statusCode(200);
    assertThat(page().getString("status")).isEqualTo("REFUSED");
    // The practice hears of the answer first.
    emails.sendDue();
    SentEmails.clear();
  }

  /** Before "Send", and between it and the moment when it leaves. */
  @Test
  void aProposalStopsWhatHasNotLeft() {
    refused();
    var change = proposed(NEW);
    assertThat(page().getList("sending.missing")).contains("CHANGE_PROPOSED");
    assertThat(sendAgain(address).statusCode()).isEqualTo(409);
    takeBack(admin, change).then().statusCode(200);

    sendAgain(address).then().statusCode(204);
    var second = proposed(NEW);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    assertThat(page().getString("sending.notSent")).isEqualTo("CHANGE_PROPOSED");
    assertThat(page().getString("status")).isEqualTo("REFUSED");
    takeBack(admin, second).then().statusCode(200);
    // Not by itself: Staff press again.
    sendings.runDue();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(
            count(
                "core.access_grant WHERE subject_id = '%s' AND ended_at IS NULL"
                    .formatted(own.request())))
        .isEqualTo("0");
  }

  /** The Request is sent, and its email still waits. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void anEmailThatWaitsLeavesOnlyToTheRightAddress(boolean approved) {
    refused();
    sendAgain(address).then().statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    var change = proposed(NEW);
    for (var time = 0; time < 3; time++) {
      emails.sendDue();
      clock.forward(Duration.ofMinutes(20));
    }
    assertThat(SentEmails.all()).isEmpty();
    decide(staff, change, approved).then().statusCode(200);
    clock.forward(Duration.ofMinutes(20));
    emails.sendDue();
    assertThat(SentEmails.all())
        .filteredOn(email -> email.text().contains("/upload#"))
        .hasSize(approved ? 0 : 1);
    assertThat(SentEmails.all()).noneMatch(email -> email.to().equals(NEW));
    clock.forward(DAY);
    emails.sendDue();
    assertThat(SentEmails.all()).noneMatch(email -> email.to().equals(NEW));
  }

  /** Whoever is first, no link is made for an address on hold. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aProposalAndASendingAtTheSameMoment(boolean proposalFirst) throws Exception {
    refused();
    var version = page().getInt("sending.version");
    var asAdmin = as(admin);
    var asStaff = as(staff);
    Callable<Response> proposes =
        () ->
            postIn(
                asAdmin,
                path(practice, "directory/entries/%s/changes".formatted(ENTRY)),
                form(admin, address, NEW));
    Callable<Response> sends =
        () ->
            postIn(
                asStaff,
                path(practice, "requests/%s/send-again".formatted(own.request())),
                Map.of(
                    "pressedBy",
                    staff.email(),
                    "address",
                    address,
                    "urgent",
                    false,
                    "version",
                    version));
    var answers =
        proposalFirst
            ? helper.whileLocked(lockOfEntry(), proposes, sends)
            : helper.whileLocked(lockOfEntry(), sends, proposes).reversed();
    answers.get(0).get().then().statusCode(200);
    assertThat(answers.get(1).get().statusCode()).isEqualTo(proposalFirst ? 409 : 204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(
            count(
                "core.access_grant WHERE purpose = 'UPLOAD' AND ended_at IS NULL AND subject_id = '%s'"
                    .formatted(own.request())))
        .isEqualTo("0");
  }

  /** The job acts on the sending while somebody proposes a change. */
  @Test
  void aSendingThatActsBesideAProposalIsOnHoldOrStopped() throws Exception {
    refused();
    sendAgain(address).then().statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    var session = as(admin);
    var answers =
        helper.<Object>whileLocked(
            lockOfEntry(),
            () -> {
              sendings.runDue();
              return null;
            },
            () ->
                postIn(
                    session,
                    path(practice, "directory/entries/%s/changes".formatted(ENTRY)),
                    form(admin, address, NEW)));
    answers.get(0).get();
    ((Response) answers.get(1).get()).then().statusCode(200);
    assertThat(page().getString("status")).isEqualTo("SENT");
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
  }

  /**
   * The swap of two addresses: both take the two mailboxes in one order, whichever of them is the
   * one that they replace.
   */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void twoThatWantToSwapDoNotWaitForEachOther(boolean isTheirsFirst) throws Exception {
    var there = remember((isTheirsFirst ? "a" : "z") + ".rooms@swapped.example");
    practices.replaceAddress(third, ROOMS.entry(), there);
    assertThat(there.compareTo(address) < 0).isEqualTo(isTheirsFirst);
    var ofPractice = as(admin);
    var ofThird = as(thirdStaff);
    // Held as everybody holds it, so that both wait for the same mailbox.
    var first = address.compareTo(there) < 0 ? address : there;
    var answers =
        helper.whileLocked(
            "SELECT pg_advisory_xact_lock(hashtextextended('filesacross mailbox %s', 0))"
                .formatted(first),
            () ->
                postIn(
                    ofPractice,
                    path(practice, "directory/entries/%s/changes".formatted(ENTRY)),
                    form(admin, address, there)),
            () ->
                postIn(
                    ofThird,
                    path(third, "directory/entries/%s/changes".formatted(ROOMS.entry())),
                    form(thirdStaff, there, address)));
    for (var answer : answers) {
      answer.get().then().statusCode(200);
    }
  }

  // What Staff can do with a Request on hold, and after it was sent to two addresses (3.8)

  /** The address is still the right one, so it hears of it. */
  @ParameterizedTest
  @ValueSource(strings = {"withdraw", "close"})
  void aRequestOnHoldCanBeEnded(String kind) {
    proposed(NEW);
    var body = new HashMap<String, Object>();
    body.put("status", "OPENED");
    body.put("since", helper.sinceOf(own.request()));
    body.put("telling", "EMAIL");
    body.put("pressedBy", staff.email());
    if (kind.equals("close")) {
      body.put("choice", "NOT_NEEDED");
      body.put("note", null);
    }
    assertThat(page().getString("stop.telling")).isEqualTo("EMAIL");
    postIn(as(staff), path(practice, "requests/%s/%s".formatted(own.request(), kind)), body)
        .then()
        .statusCode(204);
    emails.sendDue();
    assertThat(SentEmails.all())
        .extracting(EmailSender.Email::to)
        .containsExactlyInAnyOrder(address, OpenedRequests.EMAIL);
    assertThat(people.left()).hasSize(1);
  }

  /** After the change, the notice would tell somebody who isn't there any more. */
  @Test
  void afterTheChangeNobodyThereIsTold() {
    replaced(NEW);
    var telling = page().getString("stop.telling");
    assertThat(telling).isNotEqualTo("EMAIL");
    postIn(
            as(staff),
            path(practice, "requests/%s/withdraw".formatted(own.request())),
            Map.of(
                "status",
                "OPENED",
                "since",
                helper.sinceOf(own.request()),
                "telling",
                telling,
                "pressedBy",
                staff.email()))
        .then()
        .statusCode(204);
    emails.sendDue();
    assertThat(SentEmails.all())
        .noneMatch(email -> email.subject().contains(CLINIC.reference()))
        .noneMatch(email -> email.to().equals(NEW));
  }

  /**
   * It went to A, was refused there, and then the address was replaced by B. Withdrawn before the
   * email to B has left, only A can have got anything: B hears nothing, and Staff phone.
   */
  @Test
  void whatOnlyTheFirstAddressCanHaveIsToldByPhone() {
    refused();
    replaced(NEW);
    sendAgain(NEW).then().statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    assertThat(page().getString("status")).isEqualTo("SENT");
    assertThat(page().getString("stop.telling")).isEqualTo("PHONE_EARLIER");
    postIn(
            as(staff),
            path(practice, "requests/%s/withdraw".formatted(own.request())),
            Map.of(
                "status",
                "SENT",
                "since",
                helper.sinceOf(own.request()),
                "telling",
                "PHONE_EARLIER",
                "pressedBy",
                staff.email()))
        .then()
        .statusCode(204);
    clock.forward(Duration.ofHours(1));
    emails.sendDue();
    assertThat(SentEmails.all()).noneMatch(email -> email.to().equals(NEW));
    assertThat(SentEmails.all())
        .filteredOn(email -> email.to().equals(address))
        .extracting(EmailSender.Email::subject)
        .containsExactly("FilesAcross doesn't use this address any more");
  }

  // Codes that are typed with the Reference during a hold

  /** Nobody can be right then, so they never lock the link afterwards. */
  @Test
  void codesTypedDuringAHoldNeverLockTheLink() {
    var change = proposed(NEW);
    clock.forward(Duration.ofMinutes(1));
    typedByOthers(30);
    clock.forward(Duration.ofMinutes(2));
    takeBack(admin, change).then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    typedByOthers(1);
    assertThat(stateOf(own)).isEqualTo("WORKS");
    clock.forward(Duration.ofMinutes(5));
    references.runDue();
    assertThat(stateOf(own)).isEqualTo("WORKS");
    // The same without a hold.
    typedByOthers(30);
    clock.forward(Duration.ofMinutes(5));
    references.runDue();
    assertThat(stateOf(own)).isEqualTo("LOCKED");
  }

  /** One wrong code each, by people who know nothing of each other. */
  private void typedByOthers(int times) {
    for (var time = 0; time < times; time++) {
      Sites.on(Sites.VISITOR_HOST)
          .header("Origin", Sites.VISITOR_ORIGIN)
          .header("X-Forwarded-For", helper.otherAddress())
          .header("Cookie", SignInHelper.LINK_BROWSER + "=" + UUID.randomUUID() + "-invtok")
          .contentType("application/json")
          .body(Map.of("reference", CLINIC.reference(), "code", "012345", "remember", false))
          .post("/api/visitor/references/enter")
          .then()
          .statusCode(422);
    }
  }

  // Speed

  /** 3,000 open ones in 50 practices: whoever proposes or approves touches none of them. */
  @Test
  void manyOpenRequestsMakeNothingSlower() throws SQLException {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at)
          SELECT gen_random_uuid(), 'Invented Many ' || n, 'Invented Many ' || n,
            '10' || lpad(n::text, 9, '0'), gen_random_uuid(), '%1$s' FROM generate_series(1, 50) n;
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
            created_at, practice_id, sent_to, sent_mark)
          SELECT gen_random_uuid(), gen_random_uuid(), '%2$s', 'CCC-' || translate(
              lpad(to_hex(row_number() OVER ()), 3, '0'), '0123456789abcdef', '23456789CDFGHJKM'),
            'OPENED', '%1$s',
            '%1$s', p.id, '%3$s', '%4$s'
          FROM core.practice p, generate_series(1, 60) n WHERE p.name LIKE 'Invented Many%%'\
        """
            .formatted(clock.instant(), ENTRY, address, markNow()));
    helper.asAdministrator("ANALYZE transfers.request");
    assertThat(count("transfers.request WHERE entry_id = '%s'".formatted(ENTRY))).isEqualTo("3001");
    asSuperAdmin();
    // Every row of the others is held, so whoever wanted one would wait.
    var change = new String[1];
    var start = System.nanoTime();
    helper.whileHeld(
        "SELECT 1 FROM transfers.request WHERE practice_id <> '%s' FOR UPDATE"
            .formatted(practice.id()),
        () -> {
          change[0] = proposed(NEW);
          decide(staff, change[0], true)
              .then()
              .body("change.state", equalTo("WAITS_FOR_SUPER_ADMIN"));
          superAdminDecides(change[0], true).then().statusCode(200);
        });
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    getIn(asSuperAdmin(), CHANGES + "ended").then().body("changes.change.id", hasItem(change[0]));
  }

  // One reading of the clock for each decision (3)

  /** Moves on by a millisecond with each reading. */
  private static Clock movingFrom(Instant start) {
    var readings = new AtomicLong();
    return new Clock() {
      @Override
      public Instant instant() {
        return start.plusMillis(readings.getAndIncrement());
      }

      @Override
      public ZoneId getZone() {
        return ZoneOffset.UTC;
      }

      @Override
      public Clock withZone(ZoneId zone) {
        return this;
      }
    };
  }

  private enum Deciding {
    APPROVE,
    REJECT,
    TAKE_BACK,
    SUSPEND,
    JOB
  }

  /** The time to decide ends between two readings, wherever that is. It is one or the other. */
  @ParameterizedTest
  @EnumSource(Deciding.class)
  void theTimeEndsBetweenTwoReadings(Deciding what) {
    var states = new ArrayList<String>();
    for (var before = 0; before < 8; before++) {
      var id = UUID.fromString(proposed(NEW));
      var end = moment("decide_by");
      clock.stopAt(end.minusSeconds(30));
      var service =
          new Changes(
              transactions,
              calls,
              changeEmails,
              gate,
              history,
              log,
              // Never exactly the end, because that moment is allowed.
              movingFrom(end.minusMillis(before).plusNanos(500_000)));
      var scope = PracticeScope.of(practice.id());
      switch (what) {
        case APPROVE, REJECT ->
            assertDone(
                service.decide(
                    scope, SignedIn.with(staff.id(), as(staff)), id, what == Deciding.APPROVE));
        case TAKE_BACK ->
            assertDone(service.takeBack(scope, SignedIn.with(admin.id(), as(admin)), id));
        case SUSPEND ->
            transactions.run(
                scope,
                connection -> {
                  service.suspended(connection, Actor.JOB);
                  return null;
                });
        case JOB -> service.act(new Changes.Due(id, practice.id()));
      }
      states.add(states().getLast());
      clock.stopAt(end);
      work.runDue();
      helper.asAdministrator(
          """
          SET LOCAL session_replication_role = replica; DELETE FROM transfers.address_change;
          UPDATE transfers.directory_address SET address = '%s' WHERE entry_id = '%s'\
          """
              .formatted(address, ENTRY));
    }
    assertThat(states)
        .contains(what == Deciding.SUSPEND || what == Deciding.JOB ? "TIMED_OUT" : "PENDING")
        .contains(
            switch (what) {
              case APPROVE -> "APPROVED";
              case REJECT -> "REJECTED";
              case TAKE_BACK -> "TAKEN_BACK";
              case SUSPEND -> "CANCELLED";
              case JOB -> "PENDING";
            });
  }

  private static void assertDone(ChangeResult result) {
    assertThat(result).isInstanceOfAny(ChangeResult.Done.class, ChangeResult.DecidedBefore.class);
  }

  // What the page showed (9), one whose time is over (10), and an own address (8)

  @Test
  void whoSawAnotherAddressProposesNothing() {
    var before = everything();
    assertRefused(
        propose(practice, admin, form(admin, "earlier@middle.example", NEW)),
        409,
        "address-changed");
    var without = form(admin, NEW);
    assertRefused(propose(practice, admin, without), 400, "bad-request");
    assertThat(everything()).isEqualTo(before);
  }

  /** No job has written down that it is over, and it can belong to somebody else. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void oneWhoseTimeIsOverBlocksNothing(boolean isOwn) {
    if (isOwn) {
      proposed(NEW);
    } else {
      proposedByThird(NEW);
    }
    clock.forward(DAY.multipliedBy(3));
    getIn(as(staff), path(practice, "directory/entries/" + ENTRY))
        .then()
        .body("address", equalTo("CONFIRMED"))
        .body("changeProposed", equalTo(false));
    postIn(
            as(admin),
            path(practice, "directory/entries/%s/changes/check".formatted(ENTRY)),
            details(NEWER))
        .then()
        .statusCode(200);
    assertThat(states()).containsExactly("PENDING");
    proposed(NEWER);
    assertThat(states()).containsExactly("TIMED_OUT", "PENDING");
    assertThat(
            helper.asAdministrator(
                """
                SELECT practice_id || ' ' || actor_kind FROM core.history
                WHERE type = 'SHARED_ENTRY_CHANGE_TIMED_OUT'\
                """))
        .containsExactly((isOwn ? practice : third).id() + " JOB");
    assertThat(moment("ended_at"))
        .isEqualTo(
            OffsetDateTime.parse(
                    one(
                        """
                        SELECT to_char(decide_by AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
                        FROM transfers.address_change WHERE state = 'TIMED_OUT'\
                        """))
                .toInstant());
  }

  /**
   * It is asked again when it is approved, for the practice that proposed it. Of a person, or of
   * the Reply Inbox or the checked details, now or before.
   */
  @ParameterizedTest
  @ValueSource(strings = {"person", "inbox", "details"})
  void theNewAddressCanBecomeOneOfThePracticeMeanwhile(String what) {
    var change = proposed(NEW);
    switch (what) {
      case "person" -> addPerson(practice, NEW, "STAFF");
      case "inbox" ->
          helper.asAdministrator(
              """
              INSERT INTO core.reply_inbox (id, address, state, saved_at, practice_id)
              VALUES (gen_random_uuid(), '%s', 'ENDED', '%s', '%s')\
              """
                  .formatted(NEW, clock.instant(), practice.id()));
      default ->
          helper.asAdministrator(
              """
              INSERT INTO core.practice_identity (id, version, name, abn, phone, reply_inbox,
                practice_id)
              SELECT gen_random_uuid(), 1, name, abn, phone, '%s', id
              FROM core.practice WHERE id = '%s'\
              """
                  .formatted(NEW, practice.id()));
    }
    assertRefused(decide(staff, change, true), 409, "entry-own-email");
    assertRefused(superAdminDecides(change, true), 409, "entry-own-email");
    assertThat(addressNow()).isEqualTo(address);
    superAdminDecides(change, false).then().statusCode(200).body("state", equalTo("REJECTED"));
    assertRefused(propose(practice, admin, NEW), 409, "entry-own-email");
    // For another practice, it is an address as any other.
    proposedByThird(NEW);
  }

  // What the History says (11), and the work of the job (12)

  /** Its link was no use before somebody proposed a change, so nothing was put on hold. */
  @ParameterizedTest
  @ValueSource(strings = {"stopped", "locked", "over"})
  void theHistorySaysNothingOfAHoldThatHeldNothing(String why) {
    switch (why) {
      case "stopped" -> report(own.request(), "REQUEST", EmailReports.Kind.RETURNED);
      case "locked" ->
          helper.asAdministrator(
              "UPDATE core.access_grant SET locked_at = made_at WHERE id = '%s'"
                  .formatted(own.link()));
      default -> clock.stopAt(endOf(own));
    }
    var change = proposed(NEW, why.equals("stopped") ? "STOPPED" : "CHANGE_PROPOSED");
    for (var time = 0; time < 2; time++) {
      work.runDue();
    }
    takeBack(admin, change).then().statusCode(200);
    work.runDue();
    assertThat(historyOf(own.request())).noneMatch(line -> line.startsWith("ADDRESS_"));
    // What is so afterwards is still said.
    decide(staff, proposed(NEW, why.equals("stopped") ? "STOPPED" : "CHANGE_PROPOSED"), true)
        .then()
        .statusCode(200)
        .body("change.state", equalTo("APPROVED"));
    work.runDue();
    assertThat(historyOf(own.request()))
        .filteredOn(line -> line.startsWith("ADDRESS_"))
        .containsExactly("ADDRESS_REPLACED" + JOB);
  }

  /** The hold is over, but the link ended in it. The sentence for that promises nothing. */
  @Test
  void aHoldThatWasNotedAlsoEnds() {
    var change = proposed(NEW);
    work.runDue();
    report(own.request(), "REQUEST", EmailReports.Kind.RETURNED);
    work.runDue();
    takeBack(admin, change).then().statusCode(200);
    work.runDue();
    assertThat(historyOf(own.request()))
        .filteredOn(line -> line.startsWith("ADDRESS_"))
        .containsExactly("ADDRESS_ON_HOLD" + JOB, "ADDRESS_HOLD_ENDED" + JOB);
    assertThat(stateOf(own)).isEqualTo("ENDED");
  }

  /** 250 that nobody can ever note come first in the list. */
  @Test
  void manyThatFailKeepNobodyWaitingForEver() {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
            created_at, practice_id, sent_to, sent_mark)
          SELECT ('00000000-0000-0000-0000-' || lpad(n::text, 12, '0'))::uuid, gen_random_uuid(),
            '%2$s', 'CCC-' || translate(lpad(to_hex(n), 3, '0'), '0123456789abcdef',
              '23456789CDFGHJKM'),
            'OPENED', '%1$s', '%1$s', '%3$s', '%4$s', gen_random_uuid()
          FROM generate_series(1, 250) n\
        """
            .formatted(clock.instant(), ENTRY, third.id(), address));
    proposed(NEW);
    helper.asAdministrator(
        """
        CREATE FUNCTION public.fail() RETURNS trigger LANGUAGE plpgsql AS
          $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER fail BEFORE UPDATE ON transfers.request
          FOR EACH ROW WHEN (OLD.practice_id = '%s') EXECUTE FUNCTION public.fail()\
        """
            .formatted(third.id()));
    try {
      runsReachTheLastOne();
    } finally {
      helper.asAdministrator("DROP FUNCTION public.fail() CASCADE");
    }
    assertThat(
            count(
                "transfers.request WHERE practice_id = '%s' AND address_noted IS NOT NULL"
                    .formatted(third.id())))
        .isEqualTo("0");
  }

  private void runsReachTheLastOne() {
    // Each reading of the clock takes a second here, so one run looks at some thirty of them.
    var slow = new ChangeWork(transactions, changes, lifecycle, gate, everySecond());
    slow.runDue();
    assertThat(historyOf(own.request())).noneMatch(line -> line.startsWith("ADDRESS_"));
    for (var run = 0; run < 9; run++) {
      slow.runDue();
    }
    assertThat(historyOf(own.request())).contains("ADDRESS_ON_HOLD" + JOB);
  }

  private Clock everySecond() {
    var start = clock.instant();
    var readings = new AtomicLong();
    return new Clock() {
      @Override
      public Instant instant() {
        return start.plusSeconds(readings.getAndIncrement());
      }

      @Override
      public ZoneId getZone() {
        return ZoneOffset.UTC;
      }

      @Override
      public Clock withZone(ZoneId zone) {
        return this;
      }
    };
  }

  /** Half a minute for both lists, and the first one never takes all of it. */
  @Test
  void bothListsTogetherTakeHalfAMinute() {
    proposed(NEW);
    var acted = new AtomicLong();
    var endless =
        new Changes(transactions, calls, changeEmails, gate, history, log, clock) {
          @Override
          public List<Due> due(UUID after) {
            return List.of(new Due(UUID.randomUUID(), practice.id()));
          }

          @Override
          public void act(Due due) {
            acted.incrementAndGet();
          }
        };
    var time = everySecond();
    var start = time.instant();
    new ChangeWork(transactions, endless, lifecycle, gate, time).runDue();
    assertThat(acted.get()).isBetween(10L, 15L);
    assertThat(Duration.between(start, time.instant())).isLessThan(Duration.ofSeconds(33));
    assertThat(historyOf(own.request())).contains("ADDRESS_ON_HOLD" + JOB);
  }

  /** The practice that replaced it is gone, and with it the proposal (13). */
  @Test
  void aReplacementIsNotedAlsoWithoutItsProposal() {
    var theirs = otherHasOne();
    superAdminDecides(proposed(NEW), true).then().statusCode(200);
    helper.asAdministrator("DELETE FROM transfers.address_change");
    work.runDue();
    assertThat(historyOf(theirs.request())).contains("ADDRESS_REPLACED" + JOB);
    assertDead(theirs);
  }

  // What is left when nobody looks (21)

  /** Nobody opens the link again, and nothing of it is left after the job. */
  @Test
  void theJobEndsWhatNobodyVisited() {
    var theirs = otherHasOne();
    for (var each : List.of(own, theirs)) {
      each.post("/code", Map.of("token", each.token(), "codesSent", 1)).then().statusCode(200);
    }
    superAdminDecides(proposed(NEW), true).then().statusCode(200);
    work.runDue();
    for (var each : List.of(own, theirs)) {
      assertThat(left(each.request()))
          .isEqualTo("visits 0, browsers 0, codes 0, links 0, emails 0");
    }
    assertThat(left(elsewhere.request()))
        .isEqualTo("visits 1, browsers 1, codes 0, links 1, emails 0");
  }

  /** The email with the link had not left yet. */
  @Test
  void theJobEndsTheEmailThatNeverLeft() {
    refused();
    sendAgain(address).then().statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    assertThat(left(own.request())).isEqualTo("visits 0, browsers 0, codes 0, links 1, emails 1");
    replaced(NEW);
    work.runDue();
    assertThat(left(own.request())).isEqualTo("visits 0, browsers 0, codes 0, links 0, emails 0");
  }

  private String left(String request) {
    return one(
        """
        WITH g AS (SELECT id, ended_at FROM core.access_grant
          WHERE subject_id = '%1$s' AND purpose = 'UPLOAD')
        SELECT format('visits %%s, browsers %%s, codes %%s, links %%s, emails %%s',
          (SELECT count(*) FROM core.link_visit WHERE grant_id IN (SELECT id FROM g)),
          (SELECT count(*) FROM core.remembered_browser WHERE grant_id IN (SELECT id FROM g)),
          (SELECT count(*) FROM core.access_code
            WHERE grant_id IN (SELECT id FROM g) AND ended_at IS NULL),
          (SELECT count(*) FROM g WHERE ended_at IS NULL),
          (SELECT count(*) FROM core.email e LEFT JOIN core.access_code c ON c.id = e.access_code_id
            WHERE e.state = 'WAITING' AND (e.about_id = '%1$s' OR c.grant_id IN (SELECT id FROM g))))\
        """
            .formatted(request));
  }

  /** A, B, A, on the pages of the other practice (22). */
  @Test
  void afterAReversalTheOthersSeeTheRequestAsReplaced() {
    var theirs = otherHasOne();
    helper.asAdministrator(
        "UPDATE core.access_grant SET locked_at = made_at WHERE id = '%s'"
            .formatted(theirs.link()));
    assertThat(page(both.other(), otherStaff, theirs).getString("sent.lockedAt")).isNotNull();
    assertThat(lockedIn(both.other(), otherStaff, theirs)).containsExactly(true, true);
    var change = proposed(NEW);
    superAdminDecides(change, true).then().statusCode(200);
    reverse(change).then().statusCode(200);
    for (var time = 0; time < 2; time++) {
      var page = page(both.other(), otherStaff, theirs);
      assertThat(page.getString("sent.addressNews")).isEqualTo("REPLACED");
      assertThat(page.getString("stop.telling")).isNotEqualTo("EMAIL");
      assertThat(page.getString("sent.lockedAt")).isNull();
      assertThat(lockedIn(both.other(), otherStaff, theirs)).containsExactly(false, false);
      work.runDue();
    }
    assertThat(historyOf(theirs.request()))
        .filteredOn(line -> line.startsWith("ADDRESS_"))
        .containsExactly("ADDRESS_REPLACED" + JOB);
  }

  /** What the List and the Map say. */
  private List<Boolean> lockedIn(Practice of, Person who, Opened request) {
    return shownIn(of, who, request, "locked");
  }

  private List<Boolean> shownIn(Practice of, Person who, Opened request, String what) {
    var row = "requests.find { it.id == '%s' }.%s".formatted(request.request(), what);
    var session = as(who);
    return List.of(
        postIn(session, path(of, "requests/list"), Map.of("list", "OPEN"))
            .jsonPath()
            .getBoolean(row),
        getIn(session, path(of, "requests/open")).jsonPath().getBoolean(row));
  }

  // Longer by a hold, also where nobody opens the link (24)

  /** In the List and the Map, it is locked as long as it lives. */
  @Test
  void aLockedLinkIsShownLongerByTheHold() {
    helper.asAdministrator(
        "UPDATE core.access_grant SET locked_at = made_at WHERE id = '%s'".formatted(own.link()));
    var end = endOf(own);
    var change = proposed(NEW);
    clock.forward(DAY.multipliedBy(2));
    takeBack(admin, change).then().statusCode(200);
    var later = end.plus(DAY.multipliedBy(2));
    clock.stopAt(later.minusMillis(1));
    assertThat(lockedIn(practice, staff, own)).containsExactly(true, true);
    clock.stopAt(later);
    assertThat(lockedIn(practice, staff, own)).containsExactly(false, false);
  }

  /** Its own time and that of its link are over without the holds, and it still leaves. */
  @Test
  void anEmailThatWaitsLivesLongerByTheHold() {
    refused();
    sendAgain(address).then().statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    var end =
        OffsetDateTime.parse(
                one(
                    """
                    SELECT to_char(expires_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
                    FROM core.access_grant WHERE subject_id = '%s' AND ended_at IS NULL\
                    """
                        .formatted(own.request())))
            .toInstant();
    clock.stopAt(end.minus(DAY.multipliedBy(9)));
    for (var time = 0; time < 4; time++) {
      var change = proposed(NEW);
      emails.sendDue();
      clock.forward(DAY.multipliedBy(3).minusSeconds(1));
      takeBack(admin, change).then().statusCode(200);
    }
    assertThat(SentEmails.all()).isEmpty();
    assertThat(clock.instant()).isAfter(end);
    clock.forward(Duration.ofMinutes(20));
    emails.sendDue();
    assertThat(SentEmails.all()).extracting(EmailSender.Email::to).containsExactly(address);
  }

  /** The job is days late. The hold is as long as it was said, and not longer. */
  @Test
  void aLateJobMakesNoHoldLonger() {
    var theirs = otherHasOne();
    var end = endOf(theirs);
    proposed(NEW);
    clock.forward(DAY.multipliedBy(10));
    work.runDue();
    clock.stopAt(end.plus(DAY.multipliedBy(3)).minusMillis(1));
    assertThat(stateOf(theirs)).isEqualTo("WORKS");
    clock.stopAt(end.plus(DAY.multipliedBy(3)));
    assertThat(stateOf(theirs)).isEqualTo("EXPIRED");
  }

  // One mailbox for two Old Practices (25)

  @Test
  void theMailboxStaysStoppedForTheOtherOne() {
    practices.replaceAddress(third, ROOMS.entry(), address);
    report(own.request(), "REQUEST", EmailReports.Kind.RETURNED);
    var there = path(practice, "directory/entries/" + ROOMS.entry());
    getIn(as(staff), there).then().body("address", equalTo("STOPPED"));
    decide(staff, proposed(NEW, "STOPPED"), true)
        .then()
        .statusCode(200)
        .body("address", equalTo("CONFIRMED"));
    // The entry with the new address is right again, and the other one still says that it isn't.
    assertThat(count("transfers.directory_address WHERE problem IS NOT NULL")).isEqualTo("1");
    getIn(as(staff), there).then().body("address", equalTo("STOPPED"));
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET status = 'REFUSED' WHERE id = '%s'\
        """
            .formatted(elsewhere.request()));
    var page = page(practice, staff, elsewhere);
    assertThat(page.getList("sending.missing")).contains("ADDRESS_STOPPED");
    postIn(
            as(staff),
            path(practice, "requests/%s/send-again".formatted(elsewhere.request())),
            Map.of(
                "pressedBy",
                staff.email(),
                "address",
                address,
                "urgent",
                false,
                "version",
                page.getInt("sending.version")))
        .then()
        .statusCode(409);
  }

  // Calls (29)

  /** The practice called before anybody had confirmed an address, and nobody decided about it. */
  @Test
  void aCallThatWaitsIsOvertakenByAProposal() {
    helper.asAdministrator(
        """
        INSERT INTO transfers.directory_call (id, entry_id, form_id, phone, listing, address,
          called_by, called_at, needs_second, state, practice_id)
        VALUES (gen_random_uuid(), '%s', gen_random_uuid(), '%s', '%s', '%s', '%s', '%s', true,
          'WAITING', '%s')\
        """
            .formatted(
                ENTRY,
                CLINIC.phone(),
                LISTING,
                remember("first@middle.example"),
                admin.id(),
                clock.instant(),
                practice.id()));
    proposed(NEW);
    assertThat(
            helper.asAdministrator(
                "SELECT state FROM transfers.directory_call WHERE entry_id = '%s' AND called_by = '%s'"
                    .formatted(ENTRY, admin.id())))
        .contains("OVERTAKEN")
        .doesNotContain("WAITING");
    assertThat(historyOf(ENTRY))
        .containsExactly(
            "SHARED_ENTRY_CALL_OVERTAKEN PERSON {}", "SHARED_ENTRY_CHANGE_PROPOSED PERSON {}");
  }

  /** It is only written down, as for every entry that has an address. Nothing changes by it. */
  @Test
  void aCallDuringAHoldChangesNothing() {
    practices.checkCompletely(both.other(), "0255501177");
    var change = proposed(NEW);
    var mark = markNow();
    for (var email : List.of(address, NEW, NEWER)) {
      postIn(
              as(otherStaff),
              path(both.other(), "directory/entries/%s/calls".formatted(ENTRY)),
              form(otherStaff, email))
          .then()
          .statusCode(200)
          .body("address", equalTo("CHANGE_PROPOSED"))
          .body("call.state", equalTo("OVERTAKEN"))
          .body("change", nullValue());
    }
    assertThat(addressNow()).isEqualTo(address);
    assertThat(markNow()).isEqualTo(mark);
    assertThat(stateOf(own)).isEqualTo("ON_HOLD");
    decide(staff, change, true).then().statusCode(200).body("change.state", equalTo("APPROVED"));
  }

  // Beside others (30, 31)

  /** The email is on its way already, to the address that is still the right one. */
  @Test
  void aProposalWhileTheEmailIsBeingSent() {
    refused();
    sendAgain(address).then().statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    var change = new AtomicLong();
    workerWith(
            email -> {
              assertThat(email.to()).isEqualTo(address);
              proposed(NEW);
              change.incrementAndGet();
              return recording.send(email);
            })
        .sendDue();
    assertThat(change).hasValue(1);
    var token = remember(SentEmails.tokenIn(SentEmails.all().getLast()));
    var opened = new Opened(CLINIC, own.request(), token, "", new HashMap<>());
    assertThat(stateOf(opened)).isEqualTo("ON_HOLD");
    var id = one("SELECT id FROM transfers.address_change");
    decide(staff, id, true).then().statusCode(200).body("change.state", equalTo("APPROVED"));
    assertThat(stateOf(opened)).isEqualTo("ENDED");
  }

  /** Whoever is first, the mailbox is known as stopped, and the new address is a good one. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aReportBesideAnApproval(boolean isReportFirst) throws Exception {
    var change = proposed(NEW);
    var session = as(staff);
    besideAReport(
        isReportFirst,
        () ->
            postIn(
                session,
                path(practice, "directory/changes/%s/decide".formatted(change)),
                Map.of("approved", true, "pressedBy", staff.email())));
    assertThat(addressNow()).isEqualTo(NEW);
    assertThat(count("transfers.directory_address WHERE problem IS NOT NULL")).isEqualTo("0");
    assertThat(helper.asAdministrator("SELECT address || problem FROM transfers.stopped_mailbox"))
        .containsExactly(address + "RETURNED");
  }

  /** Whoever is first, the earlier address comes back as a stopped one. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aReportBesideAReversal(boolean isReportFirst) throws Exception {
    var change = replaced(NEW);
    var session = asSuperAdmin();
    besideAReport(
        isReportFirst,
        () ->
            postIn(
                session,
                CHANGES + "%s/%s/reverse".formatted(practice.id(), change),
                Map.of("pressedBy", SignInHelper.EMAIL)));
    assertThat(addressNow()).isEqualTo(address);
    getIn(as(staff), path(practice, "directory/entries/" + ENTRY))
        .then()
        .body("address", equalTo("STOPPED"));
  }

  private void besideAReport(boolean isReportFirst, Callable<Response> other) throws Exception {
    Callable<Response> reports =
        () -> {
          report(own.request(), "REQUEST", EmailReports.Kind.RETURNED);
          return null;
        };
    var both =
        isReportFirst
            ? helper.whileLocked(lockOfEntry(), reports, other).reversed()
            : helper.whileLocked(lockOfEntry(), other, reports);
    both.getFirst().get().then().statusCode(200);
    both.getLast().get();
  }

  /** The new address, or the entry, changes while the proposal waits for its turn. */
  @ParameterizedTest
  @ValueSource(strings = {"entry-email-stopped", "entry-doubtful", "address-changed"})
  void whatChangesWhileAProposalWaitsCounts(String code) throws Exception {
    var changes =
        switch (code) {
          case "entry-email-stopped" ->
              "INSERT INTO transfers.stopped_mailbox VALUES ('%s', 'RETURNED')".formatted(NEW);
          case "entry-doubtful" -> TwoPractices.MARKED;
          default -> practices.replacementOf(third, ENTRY, NEWER);
        };
    var session = as(admin);
    var form = form(admin, address, NEW);
    var answer =
        helper.whileItChanges(
            lockOfEntry() + ";" + changes,
            () ->
                postIn(
                    session,
                    path(practice, "directory/entries/%s/changes".formatted(ENTRY)),
                    form));
    assertRefused(answer, 409, code);
    assertThat(states()).doesNotContain("PENDING");
  }

  /** Only the Super Admin gets the list, and nobody who helps a practice learns of a hold. */
  @Test
  void theDatabaseGivesTheListsOnlyToWhomTheyAreFor() {
    proposed(NEW);
    var list = "SELECT count(*) FROM transfers.list_address_changes(true, NULL, 50)";
    assertThat(numberFor(PracticeScope.PLATFORM, list)).isOne();
    for (var scope : List.of(PracticeScope.NONE, PracticeScope.of(practice.id()))) {
      assertThat(numberFor(scope, list)).isZero();
    }
    var held =
        "SELECT count(*) FROM transfers.entries_on_hold('%s'::timestamptz)"
            .formatted(clock.instant());
    assertThat(numberFor(PracticeScope.of(third.id()), held)).isOne();
    assertThat(numberFor(PracticeScope.helping(practice.id()), held)).isZero();
  }

  private int numberFor(PracticeScope scope, String sql) {
    return transactions.run(
        scope,
        connection -> {
          try (var question = connection.createStatement();
              var answer = question.executeQuery(sql)) {
            answer.next();
            return answer.getInt(1);
          }
        });
  }

  /** The address of now, with its mark, and nobody's decision. */
  @Test
  void theDatabaseTakesOnlyAProposalForTheAddressOfNow() {
    var adding =
        """
        INSERT INTO transfers.address_change (id, entry_id, form_id, phone, listing, old_address,
          new_address, old_mark, proposed_by, proposed_at, remind_at, decide_by, state, second_by,
          second_at)
        VALUES (gen_random_uuid(), '%s', gen_random_uuid(), '0255501010', '%s', '%s', '%s', '%s',
          '%s', now(), now() + interval '1 day', now() + interval '3 days', 'PENDING', %s)\
        """;
    var mark = markNow();
    var approved = "'%s', now()".formatted(staff.id());
    for (var wrong :
        List.of(
            List.of(NEWER, mark, "NULL, NULL"),
            List.of(address, UUID.randomUUID().toString(), "NULL, NULL"),
            List.of(address, mark, approved))) {
      assertThatThrownBy(() ->
              asApplication(
                  practice,
                  adding.formatted(
                      ENTRY, LISTING, wrong.get(0), NEW, wrong.get(1), admin.id(), wrong.get(2))))
          .hasStackTraceContaining("begins undecided, for the address of now");
    }
    asApplication(
        practice, adding.formatted(ENTRY, LISTING, address, NEW, mark, admin.id(), "NULL, NULL"));
    assertThat(states()).containsExactly("PENDING");
  }

  /** It was approved and never used, and the entry has had another address since. */
  @Test
  void anApprovalIsNoProofForALaterMark() {
    var change = proposed(NEW);
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.address_change SET state = 'APPROVED', second_at = proposed_at,
          second_by = '%s', ended_at = proposed_at WHERE id = '%s';
        UPDATE transfers.directory_address SET mark = gen_random_uuid() WHERE entry_id = '%s'\
        """
            .formatted(staff.id(), change, ENTRY));
    assertThatThrownBy(() -> asApplication(practice, setting(NEW)))
        .hasStackTraceContaining("replaced only by an approved change");
    assertThat(addressNow()).isEqualTo(address);
  }

  /** The link has ended, so nothing is on hold. Every practice still learns of the proposal. */
  @Test
  void aProposalForAStoppedAddressIsSaidWithoutAHold() {
    var theirs = otherHasOne();
    report(own.request(), "REQUEST", EmailReports.Kind.RETURNED);
    proposed(NEW, "STOPPED");
    getIn(as(otherStaff), path(both.other(), "directory/entries/" + ENTRY))
        .then()
        .statusCode(200)
        .body("address", equalTo("STOPPED"))
        .body("changeProposed", equalTo(true))
        .body("change", nullValue());
    assertThat(page().getString("sent.addressNews")).isEqualTo("STOPPED");
    assertThat(shownIn(practice, staff, own, "onHold")).containsExactly(false, false);
    assertThat(shownIn(both.other(), otherStaff, theirs, "onHold")).containsExactly(false, false);
  }
}
