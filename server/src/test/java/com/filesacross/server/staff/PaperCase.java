package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.email.EmailWorker;
import com.filesacross.server.testing.DoubleEntries;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Asked;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.SignedPapers;
import com.filesacross.server.testing.SignedPapers.Desk;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestPapers;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/**
 * What the tests of Story 4.11 begin with: a practice that was checked, two of its Staff, and three
 * Old Practices whose addresses are confirmed. It is 24 December 2026, midday in Sydney.
 */
abstract class PaperCase {

  static final String NAME = remember("Zelda Invented-Paper");
  static final String HARBOUR = "Harbour Invented Clinic";
  static final String HILL = "Hill Imagined Medical";
  static final String RIVER = "River Madeup Doctors";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject DoubleEntries entries;
  @Inject OpenedRequests requests;
  @Inject SignedPapers papers;
  @Inject TestPapers store;
  @Inject EmailWorker emails;

  Both both;
  Practice practice;
  Person staff;
  Person colleague;
  String session;
  UUID harbour;
  UUID hill;
  UUID river;

  @BeforeEach
  void aPracticeThatAsksThree() {
    helper.startEmpty();
    papers.clear();
    both = practices.add();
    practices.nothingIsSigned();
    practice = both.one();
    practices.checkCompletely(practice, "0255501199");
    staff = practices.person(practice, "STAFF");
    colleague = practices.addStaff(practice);
    session = practices.sessionOf(staff);
    harbour = asked(HARBOUR, "Kiama", "0255501301");
    hill = asked(HILL, "Orange", "0255501302");
    river = asked(RIVER, "Taree", "0255501303");
    helper.asAdministrator("DELETE FROM core.email");
    helper.asAdministrator("TRUNCATE core.history");
    SentEmails.clear();
  }

  @AfterEach
  void asBefore() {
    papers.clear();
    clock.runNormally();
  }

  private UUID asked(String name, String suburb, String phone) {
    var entry = entries.add(practice, name, suburb, phone, false);
    practices.confirmAddress(practice, entry);
    return entry;
  }

  /** After days, the old session is over. */
  void signInAgain() {
    session = practices.sessionOf(staff);
  }

  static Map<String, Object> patient(String... changes) {
    var details =
        new HashMap<String, Object>(
            Map.of(
                "name",
                NAME,
                "dateOfBirth",
                "23/4/1961",
                "email",
                OpenedRequests.EMAIL,
                "someoneElseSigns",
                false));
    for (var at = 0; at < changes.length; at += 2) {
      details.put(
          changes[at],
          changes[at].equals("someoneElseSigns")
              ? (Object) Boolean.valueOf(changes[at + 1])
              : remember(changes[at + 1]));
    }
    return details;
  }

  private Map<String, Object> form(Map<String, Object> patient, UUID... asked) {
    return new HashMap<>(
        Map.of(
            "typedBy",
            staff.email(),
            "details",
            patient,
            "oldPractices",
            List.of(asked),
            "shown",
            List.of()));
  }

  /** A form for these Old Practices, whose Patient was checked. */
  UUID prepared(Map<String, Object> patient, UUID... asked) {
    var form = form(patient, asked);
    form.put("form", UUID.randomUUID());
    var answer = postIn(session, base() + "/signing-packs", form);
    answer.then().statusCode(200);
    var pack = UUID.fromString(answer.jsonPath().getString("id"));
    practices.checkPatient(practice, pack);
    return pack;
  }

  /** Staff correct the details, or whom the form asks. */
  Response correct(UUID pack, Map<String, Object> patient, UUID... asked) {
    var page = UUID.randomUUID();
    var opened =
        postIn(
            session,
            base() + "/signing-packs/" + pack + "/open",
            Map.of("page", page, "openedBy", staff.email()));
    opened.then().statusCode(200);
    var form = form(patient, asked);
    form.put("version", opened.jsonPath().getInt("version"));
    form.put("page", page);
    return postIn(session, base() + "/signing-packs/" + pack, form);
  }

  String base() {
    return "/api/staff/practices/" + practice.id();
  }

  String requestOf(UUID pack, UUID entry) {
    return one(
        "SELECT id FROM transfers.request WHERE (pack_id, entry_id) = ('%s', '%s')", pack, entry);
  }

  Desk desk(UUID pack, UUID entry) {
    return papers.desk(practice, requestOf(pack, entry), staff);
  }

  /** The same Request in front of a colleague. */
  Desk desk(Desk before, Person person) {
    return papers.desk(practice, before.request(), person);
  }

  String one(String sql, Object... values) {
    return helper.asAdministrator(sql.formatted(values)).getFirst();
  }

  String statusOf(Desk of) {
    return one(
        "SELECT concat_ws(' ', status, closed_reason) FROM transfers.request WHERE id = '%s'",
        of.request());
  }

  JsonPath page(Desk of) {
    var answer =
        postIn(
            practices.sessionOf(staff),
            base() + "/requests/" + of.request() + "/open",
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  Response send(Desk of) {
    var page = page(of);
    return postIn(
        practices.sessionOf(staff),
        base() + "/requests/" + of.request() + "/send",
        Map.of(
            "pressedBy",
            staff.email(),
            "address",
            one(
                """
                SELECT address FROM transfers.directory_address a JOIN transfers.request r
                  ON r.entry_id = a.entry_id WHERE r.id = '%s'\
                """,
                of.request()),
            "urgent",
            false,
            "version",
            page.getInt("sending.version")));
  }

  /** It leaves, and the Old Practice opens it with the code of its email. */
  Opened openedThere(Desk of, UUID entry) {
    emails.sendDue();
    assertDone(send(of));
    return requests.openSent(new Asked(entry, null, null, null, null), of.request());
  }

  Response end(Desk of, String how) {
    var body =
        new HashMap<String, Object>(
            Map.of(
                "status",
                one("SELECT status FROM transfers.request WHERE id = '%s'", of.request()),
                "since",
                helper.sinceOf(of.request()),
                "telling",
                page(of).getString("stop.telling"),
                "pressedBy",
                staff.email()));
    if (how.equals("close")) {
      body.put("choice", "OTHER");
      body.put("note", "An invented reason");
    }
    return postIn(
        practices.sessionOf(staff), base() + "/requests/" + of.request() + "/" + how, body);
  }

  /** What the History says about it, without what belongs to every Request. */
  List<String> historyOf(Desk of) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE subject_id = '%s' AND type NOT IN ('REQUEST_STATUS_CHANGED') ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(of.request()));
  }

  String scanState(String file) {
    return one("SELECT state FROM core.incoming_file WHERE id = '%s'", file);
  }

  static void assertRefused(Response answer, int status, String code) {
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(status);
    assertThat(answer.jsonPath().getString("code")).isEqualTo(code);
  }

  static void assertDone(Response answer) {
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(204);
  }

  /** Nobody signed it, the scan is still there, and nothing was kept of it. */
  void assertNotConfirmed(Desk by, String file) {
    assertThat(statusOf(by)).isEqualTo("WAITING_FOR_SIGNATURE");
    assertThat(scanState(file)).isEqualTo("CLEARED");
    assertNoForm();
  }

  void assertNoForm() {
    assertThat(one("SELECT count(*) FROM transfers.paper_form")).isEqualTo("0");
    assertThat(one("SELECT count(*) FROM core.stored_file WHERE state = 'STORED'")).isEqualTo("0");
    assertThat(one("SELECT count(*) FROM core.history WHERE type = 'PAPER_FORM_CONFIRMED'"))
        .isEqualTo("0");
  }
}
