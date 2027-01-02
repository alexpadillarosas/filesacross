package com.filesacross.server.staff;

import static com.filesacross.server.testing.DoubleEntries.decide;
import static com.filesacross.server.testing.DoubleEntries.holding;
import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.gate.Gate;
import com.filesacross.server.testing.DoubleEntries;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Asked;
import com.filesacross.server.testing.OpenedRequests.How;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.EntryMoves;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Sendings;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What becomes of the Requests when the Super Admin decided about their entry (Story 3.11). */
@ServerTest
class EntryMovesTest {

  private static final String STAYS = "Middle Street Clinic";
  private static final String GOES = "Middle St Medical";

  /** Every practice, so nobody goes on until the test lets go. */
  private static final String EVERY_PRACTICE = "SELECT 1 FROM core.practice FOR UPDATE";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject DoubleEntries entries;
  @Inject OpenedRequests requests;
  @Inject EntryMoves moves;
  @Inject Sendings sendings;
  @Inject EmailWorker emails;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject Gate gate;

  private Both both;
  private Practice practice;
  private Person staff;
  private String session;
  private String superAdmin;
  private int patients;

  /** The one that stays. Its address is confirmed. */
  private UUID staying;

  private String address;

  /** The one that waits. The other practice added it. */
  private UUID waiting;

  @BeforeEach
  void twoEntriesForOneClinic() {
    helper.startEmpty();
    superAdmin = helper.signedIn(helper.account());
    both = practices.add();
    practices.nothingIsSigned();
    practice = both.one();
    practices.checkCompletely(practice, "0255501199");
    practices.checkCompletely(both.other(), "0255501188");
    staff = practices.person(practice, "STAFF");
    session = practices.sessionOf(staff);
    staying = entries.add(practice, STAYS, false);
    // In another suburb than the one that stays, which Staff see before they send.
    waiting = entries.add(both.other(), GOES, "Orange", DoubleEntries.PHONE, true);
    address = practices.confirmAddress(practice, staying);
    patients = 0;
    helper.asAdministrator("DELETE FROM core.email");
    helper.asAdministrator("TRUNCATE core.history");
    SentEmails.clear();
  }

  @AfterEach
  void asBefore() {
    failNoMore();
    helper.asAdministrator("DROP SEQUENCE IF EXISTS transfers.invented_tries");
    clock.runNormally();
  }

  // What Staff do

  private String base(Practice of) {
    return "/api/staff/practices/" + of.id();
  }

  private Map<String, Object> form(Person who, String patient, UUID... asked) {
    return new HashMap<>(
        Map.of(
            "form", UUID.randomUUID(),
            "typedBy", who.email(),
            "details",
                Map.of(
                    "name",
                    remember(patient),
                    "dateOfBirth",
                    "23/4/1961",
                    "email",
                    OpenedRequests.EMAIL,
                    "someoneElseSigns",
                    false),
            "oldPractices", List.of(asked),
            "shown", List.of()));
  }

  private String newPatient() {
    patients++;
    return "Zara Invented " + "abcdefghij".substring(patients, patients + 1).repeat(4);
  }

  /** A pack for these Old Practices, whose Patient was checked. */
  private UUID prepared(UUID... asked) {
    var answer =
        postIn(session, base(practice) + "/signing-packs", form(staff, newPatient(), asked));
    answer.then().statusCode(200);
    var pack = UUID.fromString(answer.jsonPath().getString("id"));
    practices.checkPatient(practice, pack);
    return pack;
  }

  private UUID signed(UUID... asked) {
    var pack = prepared(asked);
    requests.sign(practice.withPack(pack), How.DRAWN);
    return pack;
  }

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  private String requestOf(UUID pack, UUID entry) {
    return one(
        "SELECT id FROM transfers.request WHERE (pack_id, entry_id) = ('%s', '%s')"
            .formatted(pack, entry));
  }

  private JsonPath open(String request) {
    var answer =
        postIn(
            session,
            base(practice) + "/requests/" + request + "/open",
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private Response send(String request, String to, UUID confirmed) {
    var body = new HashMap<String, Object>();
    body.put("pressedBy", staff.email());
    body.put("address", to);
    body.put("urgent", false);
    body.put("version", open(request).getInt("sending.version"));
    if (confirmed != null) {
      body.put("staying", confirmed);
    }
    return postIn(session, base(practice) + "/requests/" + request + "/send", body);
  }

  private void close(String request, String status) {
    postIn(
            session,
            base(practice) + "/requests/" + request + "/close",
            Map.of(
                "status",
                status,
                "since",
                helper.sinceOf(request),
                "telling",
                "NOBODY",
                "pressedBy",
                staff.email(),
                "choice",
                "OTHER",
                "note",
                "An invented reason"))
        .then()
        .statusCode(204);
  }

  private void merge() {
    merge(waiting);
  }

  /**
   * @param alsoSeen others that look like it
   */
  private void merge(UUID entry, UUID... alsoSeen) {
    var shown =
        Stream.concat(Stream.of(staying, waiting), Stream.of(alsoSeen)).toArray(UUID[]::new);
    decide(superAdmin, entry, "SAME", staying, shown).then().statusCode(204);
  }

  /** The lists of open and of finished ones, by their IDs. */
  private Map<String, Map<String, Object>> list(String which) {
    var answer = postIn(session, base(practice) + "/requests/list", Map.of("list", which));
    answer.then().statusCode(200);
    var found = new HashMap<String, Map<String, Object>>();
    for (var one : answer.jsonPath().<Map<String, Object>>getList("requests")) {
      found.put(one.get("id").toString(), one);
    }
    return found;
  }

  /** Stands for everything that the list of open ones shows. */
  private String mark() {
    var answer = getIn(session, base(practice) + "/requests/open/mark");
    answer.then().statusCode(200);
    return answer.jsonPath().getString("mark");
  }

  private int version(UUID pack) {
    return Integer.parseInt(
        one("SELECT version FROM transfers.signing_pack WHERE id = '%s'".formatted(pack)));
  }

  /** What never changes when it moves. */
  private List<String> datesOf(String request) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', r.reference, r.created_at, r.status_since, r.send_by, p.signed_at,
          p.appointment_date) FROM transfers.request r JOIN transfers.signing_pack p
          ON p.id = r.pack_id WHERE r.id = '%s'\
        """
            .formatted(request));
  }

  private void reject() {
    decide(superAdmin, waiting, "REJECTED", null, staying).then().statusCode(204);
  }

  private void mergeAndMove() {
    merge();
    moves.runDue();
  }

  /** Where it goes, and the name in its form when that is another one. */
  private String whereIs(String request) {
    return one(
        """
        SELECT concat_ws(' ', status, CASE entry_id WHEN '%s' THEN 'STAYS' WHEN '%s' THEN 'GOES' END,
          CASE named_as WHEN '%s' THEN 'NAMED' END) FROM transfers.request WHERE id = '%s'\
        """
            .formatted(staying, waiting, waiting, request));
  }

  private List<String> movesInHistory() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', actor_kind, subject_id, details, practice_id) FROM core.history
        WHERE type = 'RECIPIENT_MERGED' ORDER BY subject_id\
        """);
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  /** What was signed, word for word. */
  private List<String> whatWasSigned() {
    return helper.asAdministrator(
        """
        SELECT t::text FROM transfers.signed_form t UNION ALL SELECT t::text FROM transfers.signed_recipient t
        UNION ALL SELECT t::text FROM core.stored_file t ORDER BY 1\
        """);
  }

  private List<String> everything() {
    return helper.asAdministrator(
        """
        SELECT t::text FROM transfers.request t UNION ALL SELECT t::text FROM transfers.signing_pack t
        UNION ALL SELECT t::text FROM core.history t ORDER BY 1\
        """);
  }

  // SAME

  /** Nobody signs again, and what was signed still says what the Patient read. */
  @Test
  void aSignedRequestGoesToTheEntryThatStays() throws IOException {
    var pack = signed(waiting);
    var request = requestOf(pack, waiting);
    var signed = whatWasSigned();
    var dates = datesOf(request);
    var firstMark = mark();
    assertThat(open(request).getList("sending.missing")).containsExactly("POSSIBLE_DUPLICATE");

    clock.forward(Duration.ofMinutes(1));
    merge();
    var secondMark = mark();
    assertThat(secondMark).isNotEqualTo(firstMark);
    // It takes a moment. Until then nothing can be sent to either.
    assertThat(whereIs(request)).isEqualTo("READY_TO_SEND GOES");
    var before = open(request);
    assertThat(before.getList("sending.missing")).containsExactly("MERGED");
    assertThat(before.getString("staying.name")).isEqualTo(STAYS);
    assertThat(before.getString("namedAs")).isNull();
    assertThat(send(request, address, staying).statusCode()).isEqualTo(409);

    moves.runDue();
    assertThat(whereIs(request)).isEqualTo("READY_TO_SEND STAYS NAMED");
    assertThat(whatWasSigned()).isEqualTo(signed);
    assertThat(datesOf(request)).isEqualTo(dates);
    assertThat(mark()).isNotIn(firstMark, secondMark);
    assertThat(movesInHistory()).containsExactly("JOB " + request + " {} " + practice.id());
    var after = open(request);
    assertThat(after.getString("oldPractice.name")).isEqualTo(STAYS);
    assertThat(after.getMap("namedAs"))
        .isEqualTo(Map.of("name", GOES, "suburb", "Orange", "state", "NSW"));
    assertThat(after.getString("staying")).isNull();
    assertThat(after.getList("sending.missing")).isEmpty();
    assertThat(after.getString("history[0].event")).isEqualTo("RECIPIENT_MERGED");

    // D-88: Staff say once that they saw both names.
    assertRefused(send(request, address, null), 409, "names-not-confirmed");
    assertRefused(send(request, address, waiting), 409, "names-not-confirmed");
    send(request, address, staying).then().statusCode(204);
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    var clinic = new Asked(staying, STAYS, "Dubbo", DoubleEntries.PHONE, "");
    var opened = requests.openSent(clinic, request);
    assertThat(SentEmails.all()).allSatisfy(email -> assertThat(email.to()).isEqualTo(address));

    // The Old Practice finds its copy under the name that was signed.
    var seen = opened.post("/request", null);
    seen.then()
        .statusCode(200)
        .body("form.oldPractice", equalTo(GOES))
        .body("form.sameAs", equalTo(STAYS));
    try (var document = Loader.loadPDF(opened.post("/signed-form", null).asByteArray())) {
      assertThat(new PDFTextStripper().getText(document).replaceAll("\\s+", " "))
          .contains("Copy of the signed form for " + GOES)
          .doesNotContain(STAYS);
    }
    assertThat(whatWasSigned()).isEqualTo(signed);
    moves.runDue();
    assertThat(movesInHistory()).hasSize(1);
  }

  /** The form that waits is read again with the other name, and then it is that one. */
  @Test
  void anUnsignedRequestGoesThereAndNamesOnlyThatOne() {
    var pack = prepared(waiting);
    var request = requestOf(pack, waiting);
    var before = version(pack);
    mergeAndMove();
    assertThat(whereIs(request)).isEqualTo("WAITING_FOR_SIGNATURE STAYS");
    assertThat(version(pack)).isGreaterThan(before);
    assertThat(open(request).getString("namedAs")).isNull();

    requests.sign(practice.withPack(pack), How.DRAWN);
    assertThat(helper.asAdministrator("SELECT entry_id FROM transfers.signed_recipient"))
        .containsExactly(staying.toString());
    // Only one name was ever read, so there is nothing to confirm.
    send(request, address, null).then().statusCode(204);
  }

  @Test
  void aClosedOneGoesToo() {
    var signed = requestOf(signed(waiting), waiting);
    close(signed, "READY_TO_SEND");
    var unsigned = requestOf(prepared(waiting), waiting);
    close(unsigned, "WAITING_FOR_SIGNATURE");
    mergeAndMove();
    assertThat(whereIs(signed)).isEqualTo("CLOSED STAYS NAMED");
    assertThat(whereIs(unsigned)).isEqualTo("CLOSED STAYS");
    assertThat(movesInHistory()).hasSize(2);

    // The form names the old entry, and that is enough for going back to where it was.
    reopen(signed).then().statusCode(204);
    assertThat(whereIs(signed)).isEqualTo("READY_TO_SEND STAYS NAMED");
    reopen(unsigned).then().statusCode(204);
    assertThat(whereIs(unsigned)).isEqualTo("WAITING_FOR_SIGNATURE STAYS");
  }

  private Response reopen(String request) {
    return postIn(
        session,
        base(practice) + "/requests/" + request + "/reopen",
        Map.of("pressedBy", staff.email(), "since", helper.sinceOf(request)));
  }

  /** Staff open it while the job moves it. Both happen, whoever comes first. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void openingBesideTheMove(boolean isMovedFirst) throws Exception {
    var signed = requestOf(signed(waiting), waiting);
    close(signed, "READY_TO_SEND");
    merge();
    Callable<Object> moving =
        () -> {
          moves.runDue();
          return null;
        };
    Callable<Object> opening = () -> reopen(signed);
    var results =
        isMovedFirst
            ? helper.whileLocked(EVERY_PRACTICE, moving, opening)
            : helper.whileLocked(EVERY_PRACTICE, opening, moving);
    ((Response) (isMovedFirst ? results.getLast() : results.getFirst()).get())
        .then()
        .statusCode(204);
    (isMovedFirst ? results.getFirst() : results.getLast()).get();
    moves.runDue();
    assertThat(whereIs(signed)).isEqualTo("READY_TO_SEND STAYS NAMED");
    assertThat(movesInHistory()).hasSize(1);
  }

  /** The form doesn't name one that was closed, so whoever has it open can still save it. */
  @Test
  void aClosedOneThatMovesDisturbsNoCorrection() {
    var patient = newPatient();
    var made =
        postIn(
            session, base(practice) + "/signing-packs", form(staff, patient, theOther(), waiting));
    made.then().statusCode(200);
    var pack = UUID.fromString(made.jsonPath().getString("id"));
    var closed = requestOf(pack, waiting);
    close(closed, "WAITING_FOR_SIGNATURE");
    var page = UUID.randomUUID();
    var body = correctionOf(pack, page, patient, theOther(), staying);
    merge();
    var before = version(pack);
    moves.runDue();
    assertThat(whereIs(closed)).isEqualTo("CLOSED STAYS");
    assertThat(version(pack)).isEqualTo(before);
    postIn(session, base(practice) + "/signing-packs/" + pack, body).then().statusCode(200);
  }

  /** A correction of this form, as the page has it now. */
  private Map<String, Object> correctionOf(UUID pack, UUID page, String patient, UUID... asked) {
    var body = form(staff, patient, asked);
    body.remove("form");
    body.put("version", openPack(pack, page).getInt("version"));
    body.put("page", page);
    return body;
  }

  /**
   * One from the website was signed for the old entry, and nobody has accepted that yet. So it
   * stays, and nothing says that it moved, until Staff have.
   */
  @Test
  void oneFromTheWebsiteStaysUntilStaffAcceptIt() {
    var request = fromTheWebsite("NEW_FROM_WEBSITE");
    var closed = fromTheWebsite("CLOSED");
    var other = requestOf(signed(waiting), waiting);
    mergeAndMove();
    assertThat(whereIs(other)).isEqualTo("READY_TO_SEND STAYS NAMED");
    assertThat(whereIs(request)).isEqualTo("NEW_FROM_WEBSITE GOES");
    assertThat(whereIs(closed)).isEqualTo("CLOSED GOES");
    assertThat(movesInHistory()).hasSize(1);
    // Neither keeps the job busy, and nothing says that the closed one is moving.
    assertThat(practicesToMove()).isEmpty();
    assertThat(open(request).getString("staying.name")).isEqualTo(STAYS);
    assertThat(open(closed).getString("staying")).isNull();

    // Staff accept it, as a later story will do.
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        INSERT INTO transfers.signed_recipient (pack_id, entry_id, practice_id)
          SELECT pack_id, entry_id, practice_id FROM transfers.request WHERE id = '%1$s';
        UPDATE transfers.request SET status = 'READY_TO_SEND' WHERE id = '%1$s';
        SET session_replication_role = DEFAULT\
        """
            .formatted(request));
    moves.runDue();
    assertThat(whereIs(request)).isEqualTo("READY_TO_SEND STAYS NAMED");
  }

  /** It was signed there, and nobody has accepted that. */
  private String fromTheWebsite(String status) {
    var pack = signed(waiting);
    var request = requestOf(pack, waiting);
    if (status.equals("CLOSED")) {
      close(request, "READY_TO_SEND");
    }
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        UPDATE transfers.request SET status = '%s' WHERE id = '%s';
        DELETE FROM transfers.signed_recipient WHERE pack_id = '%s';
        SET session_replication_role = DEFAULT\
        """
            .formatted(status, request, pack));
    return request;
  }

  /** Nothing is sent for it, and its people find it where it belongs when they come back. */
  @Test
  void theRequestsOfASuspendedPracticeMoveToo() {
    var request = requestOf(signed(waiting), waiting);
    practices.suspend(practice);
    mergeAndMove();
    assertThat(whereIs(request)).isEqualTo("READY_TO_SEND STAYS NAMED");
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
  }

  /** Each in its own scope, and neither page says anything about the other. */
  @Test
  void theRequestsOfEveryPracticeMove() {
    var request = requestOf(signed(waiting), waiting);
    var other = practices.person(both.other(), "STAFF");
    var otherSession = practices.sessionOf(other);
    var pack =
        postIn(
                otherSession,
                base(both.other()) + "/signing-packs",
                form(other, "Yann Invented", waiting))
            .then()
            .statusCode(200)
            .extract()
            .jsonPath()
            .getString("id");
    mergeAndMove();
    var theirs = requestOf(UUID.fromString(pack), staying);
    assertThat(whereIs(request)).isEqualTo("READY_TO_SEND STAYS NAMED");
    assertThat(movesInHistory())
        .containsExactlyInAnyOrder(
            "JOB " + request + " {} " + practice.id(),
            "JOB " + theirs + " {} " + both.other().id());

    // SEPARATION: neither the page nor the lists of one say anything about the other.
    var seen =
        List.of(
            postIn(
                    session,
                    base(practice) + "/requests/" + request + "/open",
                    Map.of("page", UUID.randomUUID(), "openedBy", staff.email()))
                .asString(),
            postIn(session, base(practice) + "/requests/list", Map.of("list", "OPEN")).asString());
    assertThat(seen)
        .allSatisfy(answer ->
            assertThat(answer)
                .contains(request)
                .doesNotContain(
                    theirs,
                    pack,
                    "Yann Invented",
                    both.other().id().toString(),
                    both.other().name()));
    postIn(
            session,
            base(practice) + "/requests/" + theirs + "/open",
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()))
        .then()
        .statusCode(404);
  }

  // SAME_IN_FORM

  /** One signature, two names, one clinic: it never gets both by itself. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whenTheFormNamesBothStaffCloseOneOfTheTwo(boolean isStayingClosed) {
    var pack = signed(staying, waiting);
    var kept = requestOf(pack, staying);
    var second = requestOf(pack, waiting);
    mergeAndMove();
    assertThat(whereIs(second)).isEqualTo("READY_TO_SEND GOES");
    var page = open(second);
    assertThat(page.getList("sending.missing")).containsExactly("TWICE_IN_FORM");
    assertThat(page.getString("twice")).isEqualTo("OPEN");
    // The one that goes to the right entry says it too, and both do in the list.
    assertThat(open(kept).getString("twice")).isEqualTo("OPEN");
    assertThat(open(kept).getList("sending.missing")).isEmpty();
    assertThat(list("OPEN").get(second)).containsEntry("twice", true);
    assertThat(list("OPEN").get(kept)).containsEntry("twice", true);
    // Such a pack never keeps the job busy.
    assertThat(practicesToMove()).isEmpty();

    if (isStayingClosed) {
      close(kept, "READY_TO_SEND");
      assertThat(open(second).getList("sending.missing")).containsExactly("MERGED");
      moves.runDue();
      assertThat(whereIs(second)).isEqualTo("READY_TO_SEND STAYS NAMED");
      send(second, address, staying).then().statusCode(204);
    } else {
      close(second, "READY_TO_SEND");
      moves.runDue();
      assertThat(whereIs(second)).isEqualTo("CLOSED STAYS NAMED");
      assertThat(open(kept).getString("twice")).isNull();
      assertThat(list("OPEN").get(kept)).containsEntry("twice", null);
      assertThat(list("FINISHED").get(second)).containsEntry("twice", null);
      send(kept, address, null).then().statusCode(204);
    }
    assertThat(movesInHistory()).hasSize(1);
  }

  /** The first clinic has given the Record already, so nobody asks it again with this form. */
  @Test
  void oneThatIsCompleteIsNeverAskedAgain() {
    var pack = signed(staying, waiting);
    var complete = requestOf(pack, staying);
    var second = requestOf(pack, waiting);
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        UPDATE transfers.request SET status = 'COMPLETE' WHERE id = '%s';
        SET session_replication_role = DEFAULT\
        """
            .formatted(complete));
    mergeAndMove();
    assertThat(whereIs(second)).isEqualTo("READY_TO_SEND GOES");
    assertThat(practicesToMove()).isEmpty();
    var page = open(second);
    assertThat(page.getList("sending.missing")).containsExactly("TWICE_IN_FORM");
    assertThat(page.getString("twice")).isEqualTo("COMPLETE");
    assertThat(page.getString("staying.name")).isEqualTo(STAYS);
    assertThat(send(second, address, staying).statusCode()).isEqualTo(409);
    assertThat(open(complete).getString("twice")).isNull();
    assertThat(list("OPEN").get(second)).containsEntry("twice", true);
    assertThat(list("FINISHED").get(complete)).containsEntry("twice", null);
    close(second, "READY_TO_SEND");
  }

  /** One more entry for the same clinic, which waits too. */
  private UUID anotherThatWaits() {
    return entries.add(both.other(), "Middle Street Rooms", true);
  }

  /** Neither is the one that stays, but both are the same clinic, also before the job runs. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void twoMergedIntoAThirdAreTwiceInTheForm(boolean hasJobRun) throws Exception {
    var third = anotherThatWaits();
    var pack = prepared(waiting, third);
    var sign = signingOf(pack);
    merge(waiting, third);
    merge(third);
    if (hasJobRun) {
      moves.runDue();
      // Only one of them went there.
      assertThat(
              helper.asAdministrator(
                  "SELECT count(*) FROM transfers.request WHERE (pack_id, entry_id) = ('%s', '%s')"
                      .formatted(pack, staying)))
          .containsExactly("1");
    }
    assertRefused(code(pack), 409, "entry-twice");
    assertThat(sign.call()).isBetween(400, 499);
    assertThat(whatWasSigned()).isEmpty();
    var all =
        helper.asAdministrator(
            "SELECT id FROM transfers.request WHERE pack_id = '%s'".formatted(pack));
    assertThat(all)
        .hasSize(2)
        .allSatisfy(request -> {
          assertThat(open(request).getString("twice")).isEqualTo("OPEN");
          assertThat(list("OPEN").get(request)).containsEntry("twice", true);
        });
    close(all.getFirst(), "WAITING_FOR_SIGNATURE");
    code(pack).then().statusCode(200);
  }

  private List<UUID> practicesToMove() {
    return transactions.run(
        PracticeScope.NONE,
        connection -> {
          try (var question =
                  connection.prepareStatement(
                      "SELECT found_practice_id FROM transfers.find_practices_to_move(NULL)");
              var answer = question.executeQuery()) {
            var found = new ArrayList<UUID>();
            while (answer.next()) {
              found.add(answer.getObject(1, UUID.class));
            }
            return found;
          }
        });
  }

  /** The other packs of the practice move all the same. */
  @Test
  void aFormThatNamesBothKeepsNoOtherOneBack() {
    var twice = requestOf(signed(staying, waiting), waiting);
    var other = requestOf(signed(waiting), waiting);
    mergeAndMove();
    assertThat(whereIs(twice)).isEqualTo("READY_TO_SEND GOES");
    assertThat(whereIs(other)).isEqualTo("READY_TO_SEND STAYS NAMED");
  }

  @Test
  void anUnsignedFormThatNamesBothIsCorrectedBeforeAnybodySigns() {
    var pack = prepared(staying, waiting);
    merge();
    moves.runDue();
    assertThat(whereIs(requestOf(pack, waiting))).isEqualTo("WAITING_FOR_SIGNATURE GOES");
    assertRefused(code(pack), 409, "entry-twice");
    close(requestOf(pack, waiting), "WAITING_FOR_SIGNATURE");
    code(pack).then().statusCode(200);
  }

  /** The same by a correction, whichever of the two names Staff keep. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aCorrectionKeepsOneOfTheTwo(boolean isStayingKept) {
    var patient = newPatient();
    var made =
        postIn(session, base(practice) + "/signing-packs", form(staff, patient, staying, waiting));
    made.then().statusCode(200);
    var pack = UUID.fromString(made.jsonPath().getString("id"));
    var kept = requestOf(pack, isStayingKept ? staying : waiting);
    var gone = requestOf(pack, isStayingKept ? waiting : staying);
    mergeAndMove();
    var body = correctionOf(pack, UUID.randomUUID(), patient, isStayingKept ? staying : waiting);
    postIn(session, base(practice) + "/signing-packs/" + pack, body).then().statusCode(200);
    assertThat(whereIs(gone)).startsWith("CLOSED");
    moves.runDue();
    assertThat(whereIs(kept)).isEqualTo("WAITING_FOR_SIGNATURE STAYS");
    code(pack).then().statusCode(200);
  }

  /** The form names the merged one already, and Staff add the one that stays beside it. */
  @Test
  void aCorrectionNeverAddsTheOneThatStaysBesideTheOther() {
    var patient = newPatient();
    var made = postIn(session, base(practice) + "/signing-packs", form(staff, patient, waiting));
    made.then().statusCode(200);
    var pack = UUID.fromString(made.jsonPath().getString("id"));
    merge();
    var before = everything();
    for (var both : List.of(List.of(waiting, staying), List.of(staying, waiting))) {
      var body = correctionOf(pack, UUID.randomUUID(), patient, both.toArray(UUID[]::new));
      before = everything();
      var refused = postIn(session, base(practice) + "/signing-packs/" + pack, body);
      assertRefused(refused, 409, "entry-merged");
      refused.then().body("chosen.name", equalTo(GOES)).body("staying.name", equalTo(STAYS));
      assertThat(everything()).isEqualTo(before);
    }
    // As the button of the page does it.
    var body = correctionOf(pack, UUID.randomUUID(), patient, staying);
    postIn(session, base(practice) + "/signing-packs/" + pack, body).then().statusCode(200);
    moves.runDue();
    assertThat(whereIs(requestOf(pack, staying))).isEqualTo("WAITING_FOR_SIGNATURE STAYS");
  }

  /** Between the decision and the move, the Request that is there counts for the one that stays. */
  @Test
  void aSecondRequestForTheOneThatStaysIsNoticedBeforeTheMove() {
    var patient = newPatient();
    postIn(session, base(practice) + "/signing-packs", form(staff, patient, waiting))
        .then()
        .statusCode(200);
    merge();
    assertRefused(
        postIn(session, base(practice) + "/signing-packs", form(staff, patient, staying)),
        409,
        "request-exists");
  }

  /** It went to the entry that stays, so what happens to that address later is its own affair. */
  @Test
  void oneThatMovedAndWasSentIsSentAgainAfterAnotherAddress() {
    var request = requestOf(signed(waiting), waiting);
    mergeAndMove();
    send(request, address, staying).then().statusCode(204);
    requests.openSent(new Asked(staying, STAYS, "Dubbo", DoubleEntries.PHONE, ""), request);
    var next = remember("desk@middle.example");
    practices.replaceAddress(both.other(), staying, next);
    assertThat(list("OPEN").get(request)).containsEntry("toSendAgain", true);
    // Nobody is asked about the two names a second time.
    var body = new HashMap<String, Object>();
    body.put("pressedBy", staff.email());
    body.put("address", next);
    body.put("urgent", false);
    body.put("version", open(request).getInt("sending.version"));
    postIn(session, base(practice) + "/requests/" + request + "/send-again", body)
        .then()
        .statusCode(204);
  }

  // DIFFERENT

  /** Signed before the decision, it is refused until somebody called, and then sent. */
  @Test
  void oneOfADifferentClinicIsSentOnceItsAddressIsConfirmed() {
    var request = requestOf(signed(waiting), waiting);
    var before = datesOf(request);
    decide(superAdmin, waiting, "DIFFERENT", null, staying).then().statusCode(204);
    moves.runDue();
    assertThat(whereIs(request)).isEqualTo("READY_TO_SEND GOES");
    assertThat(open(request).getList("sending.missing")).containsExactly("ADDRESS");
    assertThat(send(request, address, null).statusCode()).isEqualTo(409);
    var own = practices.confirmAddress(practice, waiting);
    assertThat(open(request).getList("sending.missing")).isEmpty();
    send(request, own, null).then().statusCode(204);
    assertThat(datesOf(request)).isEqualTo(before);
  }

  private Response code(UUID pack) {
    return postIn(
        session,
        base(practice) + "/signing-packs/" + pack + "/form/code",
        Map.of("typedBy", staff.email(), "device", "TABLET"));
  }

  // REJECTED

  @Test
  void aRejectedOneIsNeverSentAndEndsAsBefore() {
    var signed = requestOf(signed(waiting), waiting);
    var pack = prepared(waiting);
    var unsigned = requestOf(pack, waiting);
    var before = everything();
    var mark = mark();
    reject();
    assertThat(mark()).isNotEqualTo(mark);
    moves.runDue();
    // Only the History of the entry says it. No date changed.
    assertThat(everything()).containsAll(before).hasSize(before.size() + 1);
    var page = open(signed);
    assertThat(page.getList("sending.missing")).containsExactly("REJECTED");
    assertThat(page.getBoolean("oldPractice.rejected")).isTrue();
    assertThat(send(signed, address, staying).statusCode()).isEqualTo(409);
    assertRefused(code(pack), 409, "entry-rejected");
    assertThat(list("OPEN").get(signed)).containsEntry("rejected", true);
    assertThat(list("OPEN").get(unsigned)).containsEntry("rejected", true);
    close(unsigned, "WAITING_FOR_SIGNATURE");
    close(signed, "READY_TO_SEND");
    assertThat(list("FINISHED").get(signed)).containsEntry("rejected", true);
    assertThat(open(signed).getBoolean("oldPractice.rejected")).isTrue();
  }

  // A form that is open or that was filled in

  private static Response visit(String cookie, UUID form, String what, Object body) {
    return Sites.on(VISITOR_HOST)
        .header("Origin", VISITOR_ORIGIN)
        .header("Cookie", cookie)
        .contentType("application/json")
        .body(body)
        .post("/api/visitor/forms/" + form + what);
  }

  /** The signature of a form as it was read, when it is given. */
  private Callable<Integer> signingOf(UUID pack) {
    var open = practice.withPack(pack);
    var cookie = SignInHelper.VISITOR + "=" + practices.openForm(open);
    var says =
        Sites.on(VISITOR_HOST)
            .header("Cookie", cookie)
            .get("/api/visitor/forms/" + open.openForm());
    says.then().statusCode(200);
    var signature =
        Map.of(
            "fingerprint",
            says.jsonPath().getString("says.fingerprint"),
            "confirmed",
            true,
            "method",
            "DRAWN",
            "strokes",
            List.of(List.of(100, 200, 400, 100, 700, 300), List.of(800, 50)));
    return () -> visit(cookie, open.openForm(), "/sign", signature).statusCode();
  }

  private Callable<Integer> move() {
    return () -> {
      moves.runDue();
      return 0;
    };
  }

  /** USED_MEANWHILE: nobody signs a name that they didn't read. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aSignatureBesideTheMove(boolean isSignedFirst) throws Exception {
    var pack = prepared(waiting);
    var request = requestOf(pack, waiting);
    merge();
    var sign = signingOf(pack);
    var answers =
        isSignedFirst
            // Between its two transactions anything can happen. Here it is in the second one.
            ? helper.whileLocked("SELECT 1 FROM transfers.request FOR UPDATE", sign, move())
            : helper.whileLocked(EVERY_PRACTICE, move(), sign);
    answers.get(isSignedFirst ? 1 : 0).get();
    var signed = answers.get(isSignedFirst ? 0 : 1).get();
    if (isSignedFirst) {
      assertThat(signed).isEqualTo(204);
      assertThat(whereIs(request)).isEqualTo("READY_TO_SEND STAYS NAMED");
    } else {
      assertThat(signed).isEqualTo(409);
      assertThat(whereIs(request)).isEqualTo("WAITING_FOR_SIGNATURE STAYS");
      assertThat(whatWasSigned()).isEmpty();
    }
  }

  /**
   * Somebody reads the form on the tablet when one of its Old Practices can't be asked any more.
   */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aFormThatIsOpenEndsWhenItCannotBeSigned(boolean isRejected) throws Exception {
    var pack = prepared(staying, waiting);
    var sign = signingOf(pack);
    if (isRejected) {
      reject();
    } else {
      mergeAndMove();
    }
    assertThat(sign.call()).isBetween(400, 499);
    assertThat(whatWasSigned()).isEmpty();
    assertThat(one("SELECT count(*) FROM core.access_grant WHERE end_reason = 'NOT_POSSIBLE'"))
        .isEqualTo("1");
    assertThat(whereIs(requestOf(pack, waiting))).isEqualTo("WAITING_FOR_SIGNATURE GOES");
  }

  /** USED_MEANWHILE: a new Request for the entry, in the moment of the decision. */
  @ParameterizedTest
  @CsvSource({
    "true, SAME, entry-merged",
    "false, SAME, ",
    "true, REJECTED, entry-rejected",
    "false, REJECTED, "
  })
  void aNewRequestBesideTheDecision(boolean isDecidedFirst, String decision, String code)
      throws Exception {
    var prepares = base(practice) + "/signing-packs";
    var body = form(staff, newPatient(), waiting);
    Callable<Response> prepare = () -> postIn(session, prepares, body);
    Callable<Response> decides =
        () ->
            decide(
                superAdmin, waiting, decision, decision.equals("SAME") ? staying : null, staying);
    var answers =
        isDecidedFirst
            ? helper.whileLocked(holding(waiting), decides, prepare)
            : helper.whileLocked(holding(waiting), prepare, decides);
    answers.get(isDecidedFirst ? 0 : 1).get().then().statusCode(204);
    var prepared = answers.get(isDecidedFirst ? 1 : 0).get();
    if (isDecidedFirst) {
      assertRefused(prepared, 409, code);
      prepared
          .then()
          .body("chosen.name", equalTo(GOES))
          .body("staying.name", equalTo(decision.equals("SAME") ? STAYS : null));
      assertThat(one("SELECT count(*) FROM transfers.signing_pack")).isEqualTo("2");
    } else {
      prepared.then().statusCode(200);
      moves.runDue();
      var pack = UUID.fromString(prepared.jsonPath().getString("id"));
      var now = decision.equals("SAME") ? staying : waiting;
      assertThat(requestOf(pack, now)).isNotEmpty();
      // REPEATED: the answer was lost, and the same form comes again. Nothing is made twice.
      postIn(session, prepares, body).then().statusCode(200).body("id", equalTo(pack.toString()));
    }
  }

  private JsonPath openPack(UUID pack, UUID page) {
    var answer =
        postIn(
            session,
            base(practice) + "/signing-packs/" + pack + "/open",
            Map.of("page", page, "openedBy", staff.email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  /** USED_MEANWHILE: Staff correct a form and add the entry, in the moment of the decision. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aCorrectionBesideTheDecision(boolean isDecidedFirst) throws Exception {
    var patient = newPatient();
    var made = postIn(session, base(practice) + "/signing-packs", form(staff, patient, theOther()));
    made.then().statusCode(200);
    var pack = UUID.fromString(made.jsonPath().getString("id"));
    var page = UUID.randomUUID();
    var body = form(staff, patient, theOther(), waiting);
    body.remove("form");
    body.put("version", openPack(pack, page).getInt("version"));
    body.put("page", page);
    Callable<Response> corrects =
        () -> postIn(session, base(practice) + "/signing-packs/" + pack, body);
    Callable<Response> decides = () -> decide(superAdmin, waiting, "SAME", staying, staying);
    var answers =
        isDecidedFirst
            ? helper.whileLocked(holding(waiting), decides, corrects)
            : helper.whileLocked(holding(waiting), corrects, decides);
    answers.get(isDecidedFirst ? 0 : 1).get().then().statusCode(204);
    var corrected = answers.get(isDecidedFirst ? 1 : 0).get();
    if (isDecidedFirst) {
      assertRefused(corrected, 409, "entry-merged");
    } else {
      corrected.then().statusCode(200);
      moves.runDue();
      assertThat(whereIs(requestOf(pack, staying))).isEqualTo("WAITING_FOR_SIGNATURE STAYS");
    }
  }

  /** One that has nothing to do with it. */
  private UUID theOther() {
    return both.one().directoryEntry();
  }

  /** The page still shows both names, and whoever chose the one that stays gets no second one. */
  @Test
  void aCorrectionBeforeTheMoveAsksNobodyTwice() {
    var patient = newPatient();
    var made = postIn(session, base(practice) + "/signing-packs", form(staff, patient, waiting));
    made.then().statusCode(200);
    var pack = UUID.fromString(made.jsonPath().getString("id"));
    merge();
    var page = UUID.randomUUID();
    var body = form(staff, patient, staying);
    body.remove("form");
    body.put("version", openPack(pack, page).getInt("version"));
    body.put("page", page);
    postIn(session, base(practice) + "/signing-packs/" + pack, body).then().statusCode(200);
    moves.runDue();
    assertThat(
            helper.asAdministrator(
                "SELECT entry_id || ' ' || status FROM transfers.request WHERE pack_id = '%s'"
                    .formatted(pack)))
        .containsExactly(staying + " WAITING_FOR_SIGNATURE");
    // The same Patient and clinic again, under the name that is gone from the search.
    assertRefused(
        postIn(session, base(practice) + "/signing-packs", form(staff, patient, staying)),
        409,
        "request-exists");
  }

  // A move that stopped half-way

  private void failOn(String when) {
    helper.asAdministrator(
        """
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          AS $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER invented_failure BEFORE INSERT ON core.history
          FOR EACH ROW WHEN (%s) EXECUTE FUNCTION transfers.invented_failure()\
        """
            .formatted(when));
  }

  private void failNoMore() {
    helper.asAdministrator("DROP FUNCTION IF EXISTS transfers.invented_failure CASCADE");
  }

  /** The acceptance criterion: each is moved once, and none was sent meanwhile. */
  @Test
  void aMoveThatStoppedHalfWayGoesOnWhereItWas() {
    var first = requestOf(signed(waiting), waiting);
    var second = requestOf(signed(waiting), waiting);
    var third = requestOf(signed(waiting), waiting);
    merge();
    failOn("NEW.type = 'RECIPIENT_MERGED' AND NEW.subject_id <> '%s'".formatted(first));
    moves.runDue();
    assertThat(whereIs(first)).isEqualTo("READY_TO_SEND STAYS NAMED");
    for (var request : List.of(second, third)) {
      assertThat(whereIs(request)).isEqualTo("READY_TO_SEND GOES");
      assertThat(open(request).getList("sending.missing")).containsExactly("MERGED");
      for (var confirmed : new UUID[] {staying, waiting}) {
        assertThat(send(request, address, confirmed).statusCode()).isEqualTo(409);
      }
    }
    sendings.runDue();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(movesInHistory()).hasSize(1);

    failNoMore();
    clock.forward(Duration.ofMinutes(10));
    moves.runDue();
    moves.runDue();
    for (var request : List.of(first, second, third)) {
      assertThat(whereIs(request)).isEqualTo("READY_TO_SEND STAYS NAMED");
    }
    assertThat(movesInHistory()).hasSize(3);
    assertThat(SentEmails.all()).isEmpty();
  }

  /** One that fails keeps none of the others back, and isn't tried again every few seconds. */
  @Test
  void oneThatFailsIsLeftAloneForTenMinutes() {
    var ids =
        List.of(signed(waiting), signed(waiting), signed(waiting)).stream()
            .sorted(Comparator.comparing(UUID::toString))
            .map(pack -> requestOf(pack, waiting))
            .toList();
    merge();
    helper.asAdministrator("CREATE SEQUENCE transfers.invented_tries OWNED BY NONE");
    helper.asAdministrator("GRANT USAGE ON SEQUENCE transfers.invented_tries TO PUBLIC");
    // The first one that the job takes. A number that was counted stays counted.
    failOn(
        "NEW.type = 'RECIPIENT_MERGED' AND NEW.subject_id = '%s' AND nextval('transfers.invented_tries') > 0"
            .formatted(ids.getFirst()));
    for (var run = 0; run < 3; run++) {
      moves.runDue();
      clock.forward(Duration.ofMinutes(3));
    }
    assertThat(tries()).isEqualTo("1");
    assertThat(ids)
        .map(this::whereIs)
        .containsExactly(
            "READY_TO_SEND GOES", "READY_TO_SEND STAYS NAMED", "READY_TO_SEND STAYS NAMED");
    clock.forward(Duration.ofMinutes(1));
    moves.runDue();
    assertThat(tries()).isEqualTo("2");
    failNoMore();
    moves.runDue();
    assertThat(whereIs(ids.getFirst())).isEqualTo("READY_TO_SEND GOES");
    clock.forward(Duration.ofMinutes(10));
    moves.runDue();
    assertThat(whereIs(ids.getFirst())).isEqualTo("READY_TO_SEND STAYS NAMED");
    assertThat(movesInHistory()).hasSize(3);
  }

  private String tries() {
    return one("SELECT last_value FROM transfers.invented_tries");
  }

  /** The server ends, and the next one goes on. */
  @Test
  void afterStopNoOtherMoveBegins() {
    var request = requestOf(signed(waiting), waiting);
    merge();
    var ending = new EntryMoves(transactions, lifecycle, gate, clock);
    ending.stop();
    ending.runDue();
    assertThat(whereIs(request)).isEqualTo("READY_TO_SEND GOES");
    moves.runDue();
    assertThat(whereIs(request)).isEqualTo("READY_TO_SEND STAYS NAMED");
  }

  /** It never happens. If it did, what was sent would stay, and the job wouldn't look at it. */
  @Test
  void whatWasSentIsNotEvenFound() {
    var request = requestOf(signed(waiting), waiting);
    merge();
    assertThat(practicesToMove()).containsExactly(practice.id());
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        UPDATE transfers.request SET sent_to = 'a@old.example', sent_mark = gen_random_uuid()
          WHERE id = '%s';
        SET session_replication_role = DEFAULT\
        """
            .formatted(request));
    assertThat(practicesToMove()).isEmpty();
    moves.runDue();
    assertThat(whereIs(request)).isEqualTo("READY_TO_SEND GOES");
  }

  /** Two servers look at the same time. */
  @Test
  void twoJobsAtOnceMoveEachOnce() throws Exception {
    var request = requestOf(signed(waiting), waiting);
    merge();
    var other = new EntryMoves(transactions, lifecycle, gate, clock);
    Callable<Integer> otherServer =
        () -> {
          other.runDue();
          return 0;
        };
    for (var each : helper.whileLocked(EVERY_PRACTICE, move(), otherServer)) {
      each.get();
    }
    assertThat(whereIs(request)).isEqualTo("READY_TO_SEND STAYS NAMED");
    assertThat(movesInHistory()).hasSize(1);
  }

  // Lists and the search

  @Test
  void theRequestIsFoundUnderBothNames() {
    var request = requestOf(signed(waiting), waiting);
    mergeAndMove();
    for (var typed : List.of(STAYS, GOES)) {
      postIn(
              session,
              base(practice) + "/requests/search",
              Map.of("text", typed, "statuses", List.of()))
          .then()
          .statusCode(200)
          .body("found.request.id", contains(request))
          .body("found.request.oldPractice.name", contains(STAYS))
          .body("found.request.namedAs", contains(GOES));
    }
  }

  // What other practices wait for (Stories 3.9 and 3.10)

  private boolean othersWaitForTheStaying() {
    return transactions.run(
        PracticeScope.of(both.other().id()),
        connection -> {
          try (var question =
              connection.prepareStatement(
                  """
                  SELECT transfers.other_practice_waits_for(entry_id, mark, address)
                  FROM transfers.directory_address WHERE entry_id = ?\
                  """)) {
            question.setObject(1, staying);
            try (var answer = question.executeQuery()) {
              answer.next();
              return answer.getBoolean(1);
            }
          }
        });
  }

  /**
   * A Request that was moved counts for nobody until it is sent, and then for the entry that got
   * it. So another practice can't replace that address without the Super Admin, as for any other.
   */
  @Test
  void aMovedRequestCountsForTheEntryThatItWasSentTo() {
    var request = requestOf(signed(waiting), waiting);
    assertThat(othersWaitForTheStaying()).isFalse();
    merge();
    assertThat(othersWaitForTheStaying()).isFalse();
    moves.runDue();
    assertThat(othersWaitForTheStaying()).isFalse();
    send(request, address, staying).then().statusCode(204);
    requests.openSent(new Asked(staying, STAYS, "Dubbo", DoubleEntries.PHONE, ""), request);
    assertThat(othersWaitForTheStaying()).isTrue();

    practices.proposeAddress(both.other(), staying, "new@middle.example");
    getIn(superAdmin, "/api/staff/directory/changes/waiting")
        .then()
        .statusCode(200)
        .body("changes", hasSize(1))
        .body("changes.requests", contains(1))
        .body("changes.practices", contains(1));
  }

  /** One that waits can't get an address, so no proposal about it is ever there. */
  @Test
  void whileTheAddressIsOnHoldNothingMovedIsSent() {
    var request = requestOf(signed(waiting), waiting);
    practices.proposeAddress(both.other(), staying, "new@middle.example");
    mergeAndMove();
    assertThat(whereIs(request)).isEqualTo("READY_TO_SEND STAYS NAMED");
    assertThat(open(request).getList("sending.missing")).containsExactly("CHANGE_PROPOSED");
    assertThat(send(request, address, staying).statusCode()).isEqualTo(409);
  }

  /** The list of what waits for a decision says nothing about Requests. */
  @Test
  void theSuperAdminLearnsNothingAboutRequests() {
    var before = getIn(superAdmin, "/api/staff/directory/waiting/" + waiting).asString();
    signed(waiting);
    var after = getIn(superAdmin, "/api/staff/directory/waiting/" + waiting);
    after.then().statusCode(200).body("similar", hasSize(1)).body("decision", nullValue());
    assertThat(after.asString()).isEqualTo(before);
    merge();
    getIn(superAdmin, "/api/staff/directory/waiting").then().body("entries", empty());
  }
}
