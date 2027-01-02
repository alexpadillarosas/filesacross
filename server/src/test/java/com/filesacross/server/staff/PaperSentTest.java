package com.filesacross.server.staff;

import static com.filesacross.server.testing.DoubleEntries.decide;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.jobs.CleanUp;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignedPapers;
import com.filesacross.server.testing.SignedPapers.Desk;
import com.filesacross.server.testing.StoredFiles;
import com.filesacross.server.testing.TestPapers.Question;
import com.filesacross.transfers.requests.EntryMoves;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A Request that was signed on paper, from the moment that it is ready to be sent: what the Old
 * Practice sees of it, and what becomes of it (Story 4.11).
 */
@ServerTest
class PaperSentTest extends PaperCase {

  @Inject CleanUp cleanUp;
  @Inject EntryMoves moves;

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
    assertThat(shown.getString("shown.paper.signedOn")).isEqualTo("2026-12-24");
    assertThat(shown.getString("shown.paper.kind")).isEqualTo("PDF");
    assertThat(shown.getString("shown.paper.oldPractice")).isEqualTo(HARBOUR);
    assertThat(shown.getString("shown.form")).isNull();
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
    requests.sign(practice.withPack(pack), com.filesacross.server.testing.OpenedRequests.How.DRAWN);
    by = desk(pack, harbour);
    var opened = openedThere(by, harbour);
    assertThat(shown(opened).getString("shown.paper")).isNull();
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
  @ParameterizedTest
  @ValueSource(strings = {"withdraw", "close"})
  void aRequestThatIsOpenedAgainHasItsPaper(String how) {
    signed(harbour);
    var before = facts();
    clock.forward(Duration.ofDays(20));
    assertDone(end(by, how));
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
    assertDone(end(by, "withdraw"));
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
    assertThat(shown(opened).getString("shown.paper.oldPractice"))
        .isEqualTo("Harbour Inv. Medical");
    assertThat(shown(opened).getString("shown.paper.sameAs")).isEqualTo(HARBOUR);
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
}
