package com.filesacross.server.staff;

import static com.filesacross.server.testing.DoubleEntries.decide;
import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.files.Compared;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.How;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.ReceivedFiles;
import com.filesacross.server.testing.SeenTasks;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignedPapers;
import com.filesacross.server.testing.SignedPapers.Desk;
import com.filesacross.server.testing.StoredFiles;
import com.filesacross.server.testing.TestPapers.Question;
import com.filesacross.server.testing.TestRecords;
import com.filesacross.server.testing.TestSender;
import com.filesacross.transfers.requests.EntryMoves;
import com.filesacross.transfers.requests.PatientCalls;
import com.filesacross.transfers.requests.PatientMessage;
import com.filesacross.transfers.requests.ReleaseWork;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * A Request that was signed on paper, from the moment that it is ready to be sent: what the Old
 * Practice sees of it, and what becomes of it (Story 4.11).
 */
@ServerTest
class PaperSentTest extends PaperCase {

  @Inject CleanUp cleanUp;
  @Inject EntryMoves moves;
  @Inject ReceivedFiles received;
  @Inject TestSender sender;
  @Inject ReleaseWork releases;
  @Inject TestRecords records;
  @Inject PatientCalls calls;
  @Inject Transactions transactions;
  @Inject SeenTasks seen;

  private UUID pack;
  private Desk by;

  private void signed(UUID... asked) {
    pack = prepared(patient(), asked);
    by = desk(pack, asked[0]);
    papers.sign(by);
  }

  private void runTheCleanUp() {
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
  }

  private Response reopen() {
    return postIn(
        practices.sessionOf(staff),
        base() + "/requests/" + by.request() + "/reopen",
        Map.of("pressedBy", staff.email(), "since", helper.sinceOf(by.request())));
  }

  private String facts() {
    return one(
        """
        SELECT concat_ws(' ', status, send_by, entry_id, named_as) FROM transfers.request
        WHERE id = '%s'\
        """,
        by.request());
  }

  // OLD_PRACTICE

  private static JsonPath shown(Opened opened) {
    var answer = opened.post("/request", null);
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  /** What was typed is said as that, and the scan is another call. Each one is recorded. */
  @Test
  void theOldPracticeSeesThePaperAndOnlyItsOwn() {
    signed(harbour, hill);
    var opened = openedThere(by, harbour);
    var shown = shown(opened);
    assertThat(shown.getString("paper.signedOn")).isEqualTo("2026-12-24");
    assertThat(shown.getString("paper.kind")).isEqualTo("PDF");
    assertThat(shown.getString("paper.oldPractice")).isEqualTo(HARBOUR);
    assertThat(shown.getString("form")).isNull();
    assertThat(shown.prettify()).doesNotContain(HILL);

    var before = historyOf(by).size();
    var scan = opened.post("/paper-form", null);
    scan.then().statusCode(200);
    assertThat(scan.asByteArray()).isEqualTo(SignedPapers.SCAN);
    assertThat(scan.contentType()).isEqualTo("application/octet-stream");
    assertThat(scan.header("Content-Disposition")).startsWith("attachment; ");
    assertThat(historyOf(by)).hasSize(before + 1);
    assertThat(historyOf(by).getLast()).isEqualTo("SIGNED_FORM_COPY_SAVED VISITOR {}");
    // The way of the forms on a screen doesn't give it.
    assertRefused(opened.post("/signed-form", null), 409, "signed-form-changed");
    assertThat(store.opened()).isEmpty();
  }

  /** The link ends between the store and the browser. */
  @Test
  void anOldPracticeWhoseLinkEndsGetsNoByte() {
    signed(harbour);
    var opened = openedThere(by, harbour);
    var before = historyOf(by);
    store.after(Question.KEPT, () -> assertDone(end(by, "withdraw")));
    assertRefused(opened.post("/paper-form", null), 401, "not-signed-in");
    assertThat(store.opened()).isEmpty();
    assertThat(historyOf(by)).startsWith(before.toArray(String[]::new));
    assertThat(historyOf(by)).noneMatch(entry -> entry.startsWith("SIGNED_FORM_COPY_SAVED"));
  }

  @Test
  void anOldPracticeNeverSeesAPaperThatWasChanged() {
    helper.finishSetUp(helper.newLink());
    signed(harbour);
    var opened = openedThere(by, harbour);
    var name = one("SELECT stored_name FROM core.stored_file");
    StoredFiles.put(name, "An invented scam".getBytes(StandardCharsets.UTF_8));
    assertRefused(opened.post("/paper-form", null), 409, "signed-form-changed");
    assertRefused(opened.post("/paper-form", null), 409, "signed-form-changed");
    assertThat(historyOf(by).stream().filter(entry -> entry.startsWith("SIGNED_FORM_CHANGED")))
        .hasSize(1);
    assertThat(historyOf(by)).noneMatch(entry -> entry.startsWith("SIGNED_FORM_COPY_SAVED"));
    assertThat(helper.asAdministrator("SELECT template FROM core.email WHERE file_id IS NOT NULL"))
        .containsExactly("FILE_CHANGED");
  }

  /** One that was signed on a screen has no scan, and the link says no more than that. */
  @Test
  void aFormOnAScreenIsNoPaper() {
    pack = prepared(patient(), harbour);
    requests.sign(practice.withPack(pack), How.DRAWN);
    by = desk(pack, harbour);
    var opened = openedThere(by, harbour);
    assertThat(shown(opened).getString("paper")).isNull();
    assertRefused(opened.post("/paper-form", null), 409, "signed-form-changed");
    assertRefused(by.press("/look"), 404, "not-found");
  }

  // Afterwards

  /** As a form on a screen: not in the moment of sending, and only what was sent. */
  @Test
  void aPaperThatWasSentIsLocked() {
    signed(harbour, hill);
    papers.sign(desk(pack, hill));
    var locked =
        """
        SELECT coalesce(locked_until::text, '-') FROM core.stored_file WHERE subject_id = '%s'\
        """;
    var other = requestOf(pack, hill);
    runTheCleanUp();
    assertThat(one(locked, by.request())).isEqualTo("-");
    openedThere(by, harbour);
    runTheCleanUp();
    assertThat(one(locked, by.request())).startsWith("2027-01-28 01:00:10");
    assertThat(one(locked, other)).isEqualTo("-");
  }

  /** Nobody corrects what a sending was based on, also when nothing was signed on a screen. */
  @Test
  void afterSendingTheCheckOfThePatientStays() {
    signed(harbour);
    openedThere(by, harbour);
    var answer =
        postIn(
            practices.sessionOf(staff),
            base() + "/signing-packs/" + pack + "/patient-check/withdraw",
            Map.of("version", 1, "withdrawnBy", staff.email()));
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(409);
    assertThat(one("SELECT state FROM transfers.patient_check WHERE pack_id = '%s'", pack))
        .isEqualTo("RECORDED");
  }

  /** The details can't change, and nobody is added: that would be another form. */
  @Test
  void afterTheFirstPaperTheFormIsFrozen() {
    signed(harbour, hill);
    assertRefused(
        correct(pack, patient("phone", "0491 570 156"), harbour, hill), 409, "pack-signed");
    assertRefused(correct(pack, patient(), harbour, hill, river), 409, "pack-signed");
    var page = page(desk(pack, hill));
    assertThat(page.getBoolean("frozen")).isTrue();
    assertThat(page(by).getBoolean("othersWait")).isTrue();
    papers.sign(desk(pack, hill));
    assertThat(page(by).getBoolean("othersWait")).isFalse();
  }

  /** Nobody signs again, and the date on the paper still counts. */
  @Test
  void aRequestThatIsOpenedAgainHasItsPaper() {
    signed(harbour);
    var before = facts();
    clock.forward(Duration.ofDays(20));
    assertDone(end(by, "close"));
    clock.forward(Duration.ofDays(20));
    assertDone(reopen());
    assertThat(facts()).isEqualTo(before);
    papers.desk(practice, by.request(), staff).press("/look").then().statusCode(200);
    assertThat(page(by).getList("sending.missing")).isEmpty();
  }

  /** After six months from the date on the paper, which was before the day of the confirmation. */
  @Test
  void aSignatureOnPaperGetsTooOldToBeOpenedAgain() {
    pack = prepared(patient(), harbour);
    by = desk(pack, harbour);
    var version = SignedPapers.print(by);
    clock.forward(Duration.ofDays(5));
    by = papers.desk(practice, by.request(), staff);
    var typed = papers.typed(papers.ready(by), version);
    typed.put("signedOn", "24/12/2026");
    assertDone(by.post("/confirm", typed));
    assertDone(end(by, "close"));
    clock.stopAt(java.time.Instant.parse("2027-06-23T14:00:00Z"));
    var refused = reopen();
    assertRefused(refused, 409, "cannot-reopen");
    assertThat(refused.jsonPath().getString("why")).isEqualTo("SIGNATURE_TOO_OLD");
  }

  /** The Old Practice has another name by now. The paper still says the one that was printed. */
  @Test
  void aRequestWhoseEntryWasMergedGoesWithItsPaper() {
    var superAdmin = helper.signedIn(helper.account());
    var waiting = entries.add(both.other(), "Harbour Inv. Medical", "Kiama", "0255501301", true);
    signed(waiting, hill);
    assertDone(decide(superAdmin, waiting, "SAME", harbour, harbour));
    moves.runDue();
    assertThat(statusOf(by)).isEqualTo("READY_TO_SEND");
    assertThat(
            one(
                "SELECT entry_id || ' ' || named_as FROM transfers.request WHERE id = '%s'",
                by.request()))
        .isEqualTo(harbour + " " + waiting);
    var opened = openedAfterTheMove();
    assertThat(shown(opened).getString("paper.oldPractice")).isEqualTo("Harbour Inv. Medical");
    assertThat(shown(opened).getString("paper.sameAs")).isEqualTo(HARBOUR);
  }

  /** Staff say that both are the same one, as the page asks them to. */
  private Opened openedAfterTheMove() {
    emails.sendDue();
    var page = page(by);
    assertThat(page.getList("sending.missing")).isEmpty();
    var answer =
        postIn(
            practices.sessionOf(staff),
            base() + "/requests/" + by.request() + "/send",
            Map.of(
                "pressedBy",
                staff.email(),
                "address",
                one(
                    "SELECT address FROM transfers.directory_address WHERE entry_id = '%s'",
                    harbour),
                "urgent",
                false,
                "version",
                page.getInt("sending.version"),
                "staying",
                harbour));
    assertDone(answer);
    return requests.openSent(
        new com.filesacross.server.testing.OpenedRequests.Asked(harbour, null, null, null, null),
        by.request());
  }

  /** FilesAcross didn't accept it, or Staff have it twice. Each time the page says what helps. */
  @Test
  void whatCannotBePrintedSaysWhy() {
    var superAdmin = helper.signedIn(helper.account());
    var waiting = entries.add(both.other(), "Harbour Inv. Medical", "Kiama", "0255501301", true);
    var twice = prepared(patient(), waiting, harbour, hill);
    assertDone(decide(superAdmin, waiting, "SAME", harbour, harbour));
    moves.runDue();
    var first = desk(twice, hill);
    assertRefused(first.press("/print"), 409, "entry-twice");
    for (var request :
        helper.asAdministrator(
            "SELECT id FROM transfers.request WHERE pack_id = '" + twice + "'")) {
      assertRefused(papers.desk(practice, request, staff).press("/print"), 409, "entry-twice");
    }

    var rejected = entries.add(both.other(), "Creek Inv. Medical", "Kiama", "0255501301", true);
    pack = prepared(patient("name", "Zora Invented-Second"), hill, rejected);
    papers.sign(desk(pack, hill));
    assertDone(decide(superAdmin, rejected, "REJECTED", null, harbour));
    // Nobody can choose another one for a form that is signed in part.
    assertRefused(desk(pack, rejected).press("/print"), 409, "entry-rejected-signed");
  }

  /** A suspension makes no difference to what was signed. */
  @Test
  void whileAPracticeIsSuspendedNobodyOpensThePaper() {
    signed(harbour);
    practices.suspend(practice);
    assertRefused(by.press("/look"), 403, "practice-suspended");
    for (var what : List.of("/print", "/files/add", "/confirm")) {
      assertRefused(by.press(what), 403, "practice-suspended");
    }
    assertThat(store.opened()).isEmpty();
  }

  // Together with what an Old Practice sends, and with calls

  @AfterEach
  void nothingArrives() {
    sender.clear();
    records.clear();
  }

  private Response press(String what, Object body) {
    return postIn(
        practices.sessionOf(staff), base() + "/requests/" + by.request() + "/" + what, body);
  }

  private List<String> received(Opened opened) {
    var files = received.receive(opened, 1);
    press("files/" + files.getFirst() + "/download", Map.of("openedBy", staff.email()))
        .then()
        .statusCode(200);
    return files;
  }

  private List<String> emailsOf(String template) {
    return helper.asAdministrator("SELECT id FROM core.email WHERE template = '" + template + "'");
  }

  /**
   * The scan that arrived is still being removed, with the marks of something that the practice
   * has. It is none of the files that an Old Practice sent, and no clean-up takes it for one.
   */
  @Test
  void aScanThatIsStillThereIsNoReceivedFile() {
    signed(harbour);
    var opened = openedThere(by, harbour);
    var scan =
        "SELECT concat_ws(' ', state, number, passed_at IS NOT NULL) FROM core.incoming_file"
            + " WHERE purpose = 'PAPER_FORM'";
    assertThat(one(scan)).isEqualTo("REMOVING 1 t");
    var files = received(opened);
    assertThat(one(scan)).isEqualTo("REMOVING 1 t");
    assertThat(one("SELECT number FROM core.incoming_file WHERE id = '%s'", files.getFirst()))
        .isEqualTo("1");
    var page = page(by);
    assertThat(page.getList("rounds")).hasSize(1);
    assertThat(page.getList("rounds[0].files.id")).isEqualTo(files);
    assertThat(page.getInt("received.files")).isEqualTo(1);
    assertThat(seen.reasons(practice, "request-" + by.request())).containsExactly("RECORD_ARRIVED");

    // Long after the end of a scan, and long before that of the file.
    clock.forward(Duration.ofDays(3));
    runTheCleanUp();
    assertThat(emailsOf("FILES_DELETED_SOON")).isEmpty();
    assertThat(one("SELECT transfers.count_late_ends('%s')", clock.instant())).isEqualTo("0");
    // Years later only that file is late.
    assertThat(
            one(
                "SELECT transfers.count_late_ends('%s')",
                clock.instant().plus(Duration.ofDays(4000))))
        .isEqualTo("1");
    assertThat(historyOf(by)).noneMatch(entry -> entry.startsWith("UNCONFIRMED_FILES_DELETED"));
    assertThat(scanState(files.getFirst())).isEqualTo("PASSED");

    assertDone(press("right-patient", received.press(staff, files)));
    assertThat(statusOf(by)).isEqualTo("COMPLETE");
    assertThat(historyOf(by))
        .filteredOn(entry -> entry.startsWith("RECEIVED_FILES_CONFIRMED"))
        .singleElement()
        .asString()
        .contains("1")
        .doesNotContain("2");
    // The examples of the practice have tasks of their own.
    assertThat(seen.of(practice).getList("tasks.request")).doesNotContain(by.request());
  }

  /**
   * A file is missing in the Record (Story 4.13). It can be added as for a form on a screen, and
   * the scan is never one of its files, for nobody.
   */
  @Test
  void aMissingFileIsAddedToWhatWasSignedOnPaper() {
    signed(harbour);
    var scan = one("SELECT id FROM core.incoming_file WHERE purpose = 'PAPER_FORM'");
    var opened = openedThere(by, harbour);
    assertThat(TestSender.files(opened).getList("files")).isEmpty();
    opened.post("/paper-form", null).then().statusCode(200);
    var first = sender.upload(opened, remember("invented record.pdf"));
    sender.sendWithout(opened, first, sender.upload(opened, remember("invented locked.pdf")));
    releases.runDue();
    assertThat(statusOf(by)).isEqualTo("RECEIVED");

    var listed = TestSender.files(opened);
    assertThat(listed.getList("adding.sent.name")).containsExactly("invented record.pdf");
    assertThat(listed.getList("adding.missing.name")).containsExactly("invented locked.pdf");
    assertThat(listed.getList("files")).isEmpty();
    assertThat(listed.prettify()).doesNotContain(scan);
    // The link is only for the missing file now, and no more for what was signed.
    assertRefused(opened.post("/paper-form", null), 401, "not-signed-in");
    assertRefused(opened.post("/request", null), 401, "not-signed-in");
    opened.post("/files/" + scan + "/leave-out", null).then().statusCode(404);
    assertThat(page(by).getList("rounds.files.id")).isEqualTo(List.of(List.of(first)));

    var later = sender.upload(opened, remember("invented unlocked.pdf"));
    TestSender.sendMissing(opened, later).then().statusCode(200);
    sender.check(later, Compared.MATCHED);
    releases.runDue();
    var page = page(by);
    assertThat(page.getList("rounds.files.id")).isEqualTo(List.of(List.of(later), List.of(first)));
    assertThat(page.getMap("adding")).isNull();
    // The newest time only, and nothing is missing any more.
    assertThat(page.getInt("received.files")).isEqualTo(1);
    assertThat(page.getList("received.leftOut")).isEmpty();
    assertThat(
            one(
                "SELECT concat_ws(' ', state, number) FROM core.incoming_file WHERE id = '%s'",
                scan))
        .isEqualTo("REMOVING 1");
    assertThat(one("SELECT count(*) FROM transfers.paper_form")).isEqualTo("1");
  }

  /** Nobody signs again for more files, and the new link shows the same scan. */
  @Test
  void aPaperIsGoodForASecondSending() {
    signed(harbour);
    var opened = openedThere(by, harbour);
    var files = received(opened);
    assertDone(press("right-patient", received.press(staff, files)));
    assertThat(statusOf(by)).isEqualTo("COMPLETE");
    emails.sendDue();
    SentEmails.clear();

    // A check of the Patient that is missing can still be recorded, or nobody could ask.
    assertThat(page(by).getBoolean("canCheckPatient")).isFalse();
    helper.asAdministrator("DELETE FROM transfers.patient_check");
    assertThat(page(by).getList("moreFiles.missing")).isEqualTo(List.of("PATIENT_CHECK"));
    assertThat(page(by).getBoolean("canCheckPatient")).isTrue();
    practices.checkPatient(practice, pack);

    var page = page(by);
    assertThat(page.getList("moreFiles.missing")).isEmpty();
    var message = remember("Page two of the invented letter");
    assertDone(
        press(
            "more-files",
            Map.of(
                "pressedBy",
                staff.email(),
                "press",
                UUID.randomUUID(),
                "status",
                "COMPLETE",
                "since",
                page.getString("since"),
                "newest",
                page.getString("moreFiles.newest"),
                "address",
                page.getString("moreFiles.address"),
                "message",
                message)));
    assertThat(statusOf(by)).isEqualTo("SENT");
    assertRefused(opened.post("/paper-form", null), 401, "not-signed-in");

    var again = requests.openNewest(opened);
    var shown = shown(again);
    assertThat(shown.getString("asked.message")).isEqualTo(message);
    assertThat(shown.getString("paper.signedOn")).isEqualTo("2026-12-24");
    assertThat(shown.getString("paper.oldPractice")).isEqualTo(HARBOUR);
    var scan = again.post("/paper-form", null);
    scan.then().statusCode(200);
    assertThat(scan.asByteArray()).isEqualTo(SignedPapers.SCAN);
    assertThat(one("SELECT count(*) FROM transfers.paper_form")).isEqualTo("1");
  }

  /**
   * It arrived another way, and then a page was missing. The scan is the signature and no file that
   * came, so nothing deletes or counts it, and nobody signs again.
   */
  @Test
  void aPaperStaysWhenTheRecordArrivedAnotherWay() {
    signed(harbour);
    var opened = openedThere(by, harbour);
    var rows =
        """
        SELECT f::text || p::text FROM transfers.paper_form p
          JOIN core.stored_file f ON f.subject_id = p.request_id\
        """;
    var before = helper.asAdministrator(rows);
    assertThat(before).isNotEmpty();
    var page = page(by);
    assertThat(page.getString("arriving.heldUntil")).isNull();
    assertDone(
        press(
            "arrived",
            Map.of(
                "pressedBy",
                staff.email(),
                "route",
                "PAPER",
                "status",
                page.getString("status"),
                "since",
                page.getString("since"),
                "telling",
                page.getString("arriving.telling"))));
    assertThat(statusOf(by)).isEqualTo("COMPLETE");
    assertThat(page(by).getBoolean("filesDeleted")).isFalse();
    assertRefused(opened.post("/paper-form", null), 401, "not-signed-in");
    assertThat(helper.asAdministrator(rows)).isEqualTo(before);
    emails.sendDue();
    SentEmails.clear();

    assertDone(
        press(
            "more-files",
            Map.of(
                "pressedBy",
                staff.email(),
                "press",
                UUID.randomUUID(),
                "status",
                "COMPLETE",
                "since",
                page(by).getString("since"),
                "address",
                page(by).getString("moreFiles.address"),
                "message",
                "An invented page")));
    var scan = requests.openNewest(opened).post("/paper-form", null);
    scan.then().statusCode(200);
    assertThat(scan.asByteArray()).isEqualTo(SignedPapers.SCAN);
  }

  private void tell(Desk about) {
    transactions.run(
        PracticeScope.of(practice.id()),
        connection -> {
          calls.add(connection, UUID.fromString(about.request()), PatientMessage.ARRIVED);
          return null;
        });
  }

  /**
   * One form, signed on paper by one person and for the other Old Practice on a screen by another
   * one. Each Request names whoever signed it, in the list, on its page and when the call is done.
   */
  @Test
  void whoeverSignedOnPaperIsPhonedAboutThatRequestOnly() {
    pack = prepared(patient("someoneElseSigns", "true", "phone", "0491 570 006"), harbour, hill);
    by = desk(pack, harbour);
    var other = desk(pack, hill);
    var version = SignedPapers.print(by);
    var typed = papers.typed(papers.ready(by), version);
    var signer = SignedPapers.signer();
    signer.put("phone", "0491 570 157");
    typed.put("signer", signer);
    tell(other);
    assertThat(calledAbout(other)).isEqualTo(NAME + " 0491570006 false");
    assertDone(by.post("/confirm", typed));
    tell(by);
    assertThat(calledAbout(by)).isEqualTo(SignedPapers.SIGNER + " 0491570157 true");
    // Nobody has signed this one yet.
    assertThat(calledAbout(other)).isEqualTo(NAME + " 0491570006 false");

    requests.sign(practice.withPack(pack), How.PARENT);
    assertThat(calledAbout(by)).isEqualTo(SignedPapers.SIGNER + " 0491570157 true");
    assertThat(calledAbout(other)).isEqualTo(OpenedRequests.SIGNER + " 0491570156 true");

    assertDone(toldAbout(by));
    assertThat(seen.ids(practice))
        .contains("patient-" + other.request())
        .doesNotContain("patient-" + by.request());
    assertThat(historyOf(by)).anyMatch(entry -> entry.startsWith("PERSON_TOLD PERSON"));
    assertThat(historyOf(other)).noneMatch(entry -> entry.startsWith("PERSON_TOLD"));
  }

  /** The emails to people about this Request, in the order in which they were made. */
  private List<String> emailedAbout(Desk about) {
    return helper.asAdministrator(
        """
        SELECT template || ' ' || recipient FROM core.email
        WHERE template LIKE 'PERSON\\_%%' AND about_id = '%s' ORDER BY id\
        """
            .formatted(about.request()));
  }

  /** As above, by email. The Patient has an address, and nothing goes there. */
  @Test
  void whoeverSignedOnPaperIsEmailedAboutThatRequestOnly() {
    pack = prepared(patient("someoneElseSigns", "true"), harbour, hill);
    by = desk(pack, harbour);
    var other = desk(pack, hill);
    papers.sign(by);
    requests.sign(practice.withPack(pack), How.PARENT);
    clock.forward(Duration.ofSeconds(1));
    assertDone(end(by, "withdraw"));
    assertDone(end(other, "withdraw"));
    assertThat(emailedAbout(by)).containsExactly("PERSON_WITHDRAWN " + SignedPapers.SIGNER_EMAIL);
    assertThat(emailedAbout(other))
        .containsExactly("PERSON_WITHDRAWN " + OpenedRequests.SIGNER_EMAIL);
    assertThat(historyOf(by))
        .last(InstanceOfAssertFactories.STRING)
        .startsWith("PERSON_EMAILED JOB")
        .contains("SOMEONE_ELSE");
    assertThat(callsAbout(by)).isEmpty();
    assertThat(callsAbout(other)).isEmpty();
  }

  /** One is signed on paper. For the other one, nobody knows yet who will, so somebody phones. */
  @Test
  void whoeverSignedOnPaperHearsNothingOfTheOneThatWaits() {
    pack = prepared(patient("someoneElseSigns", "true", "phone", "0491 570 006"), harbour, hill);
    by = desk(pack, harbour);
    var other = desk(pack, hill);
    papers.sign(by);
    clock.forward(Duration.ofSeconds(1));
    assertDone(end(other, "close"));
    assertDone(end(by, "close"));
    assertThat(emailedAbout(by)).containsExactly("PERSON_PROBLEM " + SignedPapers.SIGNER_EMAIL);
    assertThat(callsAbout(by)).isEmpty();
    assertThat(emailedAbout(other)).isEmpty();
    assertThat(callsAbout(other)).containsExactly("PROBLEM");
    assertThat(calledAbout(other)).isEqualTo(NAME + " 0491570006 false");
  }

  /**
   * The email to the Patient waits. Then Staff correct who signs, and somebody else signs the other
   * one on paper. So it doesn't leave, and somebody phones about it instead.
   */
  @Test
  void anEmailToTheEarlierReaderDoesNotLeaveAfterAPaper() {
    pack = prepared(patient("phone", "0491 570 006"), harbour, hill);
    var other = desk(pack, harbour);
    by = desk(pack, hill);
    assertDone(end(other, "close"));
    assertThat(emailedAbout(other)).containsExactly("PERSON_PROBLEM " + OpenedRequests.EMAIL);
    correctWhoSigns();
    papers.sign(by);
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(callsAbout(other)).containsExactly("PROBLEM");
    assertThat(calledAbout(other)).isEqualTo(NAME + " 0491570006 false");
    assertThat(historyOf(other))
        .last(InstanceOfAssertFactories.STRING)
        .startsWith("PERSON_NOT_EMAILED JOB")
        .contains("NOT_DELIVERED");
    assertThat(emailedAbout(by)).isEmpty();
    assertThat(callsAbout(by)).isEmpty();
  }

  /** The same with only one Request. It opens again, so that email is no news any more. */
  @Test
  void whoeverSignsOnPaperLaterHearsWhatTheEarlierReaderNeverGot() {
    pack = prepared(patient(), hill);
    by = desk(pack, hill);
    assertDone(end(by, "close"));
    assertThat(emailedAbout(by)).containsExactly("PERSON_PROBLEM " + OpenedRequests.EMAIL);
    clock.forward(Duration.ofSeconds(1));
    assertDone(reopen());
    correctWhoSigns();
    papers.sign(by);
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(callsAbout(by)).isEmpty();
    clock.forward(Duration.ofSeconds(1));
    assertDone(end(by, "close"));
    emails.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> assertThat(email.to()).isEqualTo(SignedPapers.SIGNER_EMAIL));
  }

  private void correctWhoSigns() {
    correct(pack, patient("someoneElseSigns", "true", "phone", "0491 570 006"), hill)
        .then()
        .statusCode(200);
  }

  private List<String> callsAbout(Desk about) {
    return helper.asAdministrator(
        "SELECT about FROM transfers.patient_call WHERE request_id = '%s'"
            .formatted(about.request()));
  }

  /** What somebody said on the phone before the form was signed, whoever signed it hasn't heard. */
  @Test
  void whatWasToldBeforeThePaperDoesNotCountForWhoeverSignedIt() {
    pack = prepared(patient("someoneElseSigns", "true"), harbour);
    by = desk(pack, harbour);
    assertDone(end(by, "close"));
    assertThat(emailedAbout(by)).isEmpty();
    assertDone(toldAbout(by));
    clock.forward(Duration.ofSeconds(1));
    assertDone(reopen());
    papers.sign(by);
    clock.forward(Duration.ofSeconds(1));
    assertDone(end(by, "close"));
    assertThat(emailedAbout(by)).containsExactly("PERSON_PROBLEM " + SignedPapers.SIGNER_EMAIL);

    // Now it was said to the same person, within a day.
    clock.forward(Duration.ofSeconds(1));
    assertDone(reopen());
    clock.forward(Duration.ofSeconds(1));
    assertDone(end(by, "close"));
    assertThat(emailedAbout(by)).hasSize(1);
  }

  /** Somebody phoned, and says so. */
  private Response toldAbout(Desk about) {
    return postIn(
        practices.sessionOf(staff),
        base() + "/requests/" + about.request() + "/told",
        Map.of(
            "pressedBy",
            staff.email(),
            "calls",
            helper.asAdministrator(
                "SELECT id FROM transfers.patient_call WHERE request_id = '%s'"
                    .formatted(about.request()))));
  }

  /** The list and the page of the Request say the same. */
  private String calledAbout(Desk about) {
    var row = "tasks.find { it.id == 'patient-%s' }.".formatted(about.request());
    var tasks = seen.of(practice);
    var call = "waiting.calls.find { it.about == 'PATIENT' }.";
    var page = page(about);
    assertThat(page.getString(call + "name")).isEqualTo(tasks.getString(row + "callName"));
    assertThat(page.getString(call + "phone")).isEqualTo(tasks.getString(row + "phone"));
    return tasks.getString(row + "callName")
        + " "
        + tasks.getString(row + "phone")
        + " "
        + Boolean.TRUE.equals(tasks.getObject(row + "signer", Boolean.class));
  }
}
