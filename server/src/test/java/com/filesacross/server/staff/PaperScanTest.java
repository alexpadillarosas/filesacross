package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.files.CheckWork;
import com.filesacross.core.files.FileCheck.Answer;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.RemovalWork;
import com.filesacross.core.files.ScanWork;
import com.filesacross.server.testing.OpenedRequests.How;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignedPapers;
import com.filesacross.server.testing.SignedPapers.Desk;
import com.filesacross.server.testing.TestChecks;
import com.filesacross.server.testing.TestScans;
import com.filesacross.server.testing.TestUploads;
import com.filesacross.server.testing.TestUploads.Question;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The scan of a form on paper, until somebody confirms it or it is gone (Story 4.11). */
@ServerTest
class PaperScanTest extends PaperCase {

  private static final long MEGABYTE = 1024 * 1024;
  private static final String FILE_NAME = remember("Zelda scanned at home.PDF");

  @Inject TestUploads uploads;
  @Inject TestScans scanner;
  @Inject TestChecks checks;
  @Inject ScanWork scans;
  @Inject CheckWork work;
  @Inject RemovalWork removals;

  private Desk waiting() {
    return desk(prepared(patient(), harbour), harbour);
  }

  private static Response add(Desk by, String name, long size) {
    var file = SignedPapers.file(name, 1);
    file.put("size", size);
    return by.post("/files/add", file);
  }

  private static String added(Desk by) {
    var answer = add(by, "scan.pdf", SignedPapers.SCAN.length);
    answer.then().statusCode(200);
    return answer.jsonPath().getString("file");
  }

  private static void assertState(Desk by, String state) {
    var answer = by.see();
    answer.then().statusCode(200);
    assertThat(answer.jsonPath().getString("file.state")).isEqualTo(state);
  }

  /** What the page shows on the whole way. The name is nowhere. */
  @Test
  void aScanGoesThroughEveryCheckBeforeAnybodyOpensIt() {
    var by = waiting();
    assertThat(by.see().jsonPath().getMap("$"))
        .containsEntry("file", null)
        .containsEntry("refused", null)
        .containsEntry("keptUntil", null);
    var answer = add(by, FILE_NAME, SignedPapers.SCAN.length);
    answer.then().statusCode(200);
    var file = answer.jsonPath().getString("file");
    assertState(by, "UPLOADING");
    assertRefused(by.press("/look"), 404, "not-found");
    papers.send(by, file, SignedPapers.SCAN);
    assertDone(by.press("/files/" + file + "/finish"));
    assertState(by, "CHECKING");
    assertRefused(by.press("/look"), 404, "not-found");
    papers.say(file, "NO_THREATS_FOUND");
    scans.runDue();
    // No virus, and still nobody knows what it is.
    assertState(by, "CHECKING");
    assertRefused(by.press("/look"), 404, "not-found");
    work.runDue();
    assertState(by, "READY");
    var question = checks.asked().getLast();
    assertThat(question.wanted()).isNull();
    assertThat(question.dots()).isEqualTo(150_000_000);
    var ready = by.see().jsonPath();
    assertThat(ready.getBoolean("lookedAt")).isFalse();
    assertThat(ready.getString("keptUntil")).isEqualTo("2026-12-25T01:00:00Z");
    by.press("/look").then().statusCode(200);
    assertThat(by.see().jsonPath().getBoolean("lookedAt")).isTrue();
    assertThat(desk(by, colleague).see().jsonPath().getBoolean("lookedAt")).isFalse();
    assertThat(helper.placesOf("scanned at home")).isEmpty();
  }

  // BAD_FILE

  @ParameterizedTest
  @CsvSource({
    "scan.heic, 5, KIND",
    "scan.tiff, 5, KIND",
    "scan.zip, 5, KIND",
    "scan, 5, KIND",
    "scan.pdf.exe, 5, KIND",
    "scan.pdf, 0, EMPTY",
    "scan.pdf, 20971521, TOO_LARGE"
  })
  void whatIsNoScanLeavesTheOneBefore(String name, long size, String why) {
    var by = waiting();
    var file = papers.ready(by);
    var refused = add(by, name, size);
    assertRefused(refused, 422, "file-refused");
    assertThat(refused.jsonPath().getString("why")).isEqualTo(why);
    assertThat(scanState(file)).isEqualTo("CLEARED");
  }

  /** And no setting of the Records touches that. */
  @Test
  void twentyMegabytesAreTakenWhateverIsSwitchedOffForRecords() {
    var by = waiting();
    helper.asAdministrator(
        """
        INSERT INTO core.setting VALUES ('upload.accept-pdf', 2), ('upload.accept-png', 2),
          ('upload.accept-jpg', 2), ('upload.size', 100), ('upload.files', 10)\
        """);
    var limits = by.see().jsonPath();
    assertThat(limits.getList("limits.endings")).containsExactly("pdf", "png", "jpg", "jpeg");
    assertThat(limits.getLong("limits.size")).isEqualTo(20 * MEGABYTE);
    for (var name : List.of("a.pdf", "b.PNG", "c.jpg", "d.jpeg")) {
      add(by, name, 20 * MEGABYTE).then().statusCode(200);
    }
    papers.ready(by);
  }

  @ParameterizedTest
  @EnumSource(
      value = RefusedWhy.class,
      names = {"DAMAGED", "PASSWORD"})
  void whatTheCheckRefusesIsGoneAndThePageSaysWhy(RefusedWhy why) {
    var by = waiting();
    var version = SignedPapers.print(by);
    var file = papers.attach(by, SignedPapers.SCAN);
    checks.answer(new Answer.Refused(why, null));
    papers.say(file, "NO_THREATS_FOUND");
    scans.runDue();
    work.runDue();
    assertThat(scanState(file)).isEqualTo("REMOVING");
    assertThat(by.see().jsonPath().getString("refused")).isEqualTo(why.name());
    assertRefused(by.press("/look"), 404, "not-found");
    assertRefused(by.post("/confirm", papers.typed(file, version)), 409, "files-changed");
    assertThat(statusOf(by)).isEqualTo("WAITING_FOR_SIGNATURE");
    assertNoForm();
    // The next one brings the page back to normal.
    checks.clear();
    papers.ready(by);
    assertThat(by.see().jsonPath().getString("refused")).isNull();
  }

  /** The scanner learns new viruses, also while somebody types. */
  @Test
  void aVirusBeforeTheConfirmationTakesTheScanAway() {
    var by = waiting();
    var version = SignedPapers.print(by);
    var file = papers.ready(by);
    papers.say(file, "THREATS_FOUND");
    scans.runDue();
    assertThat(by.see().jsonPath().getString("refused")).isEqualTo("VIRUS");
    assertRefused(by.press("/look"), 404, "not-found");
    assertRefused(by.post("/confirm", papers.typed(file, version)), 409, "files-changed");
    assertNoForm();
    assertThat(lateViruses()).isEqualTo("0");
  }

  private String lateViruses() {
    return one("SELECT count(*) FROM core.scan_alert WHERE kind = 'VIRUS_AFTER_RELEASE'");
  }

  /** The practice has it, and it stays. The Super Admin hears of it, once. */
  @Test
  void aVirusAfterTheConfirmationTellsTheSuperAdmin() {
    var by = waiting();
    var version = SignedPapers.print(by);
    var file = papers.ready(by);
    assertDone(by.post("/confirm", papers.typed(file, version)));
    papers.say(file, "NO_THREATS_FOUND");
    scans.runDue();
    assertThat(lateViruses()).isEqualTo("0");
    papers.say(file, "THREATS_FOUND");
    papers.say(file, "THREATS_FOUND");
    scans.runDue();
    assertThat(scanner.left()).isZero();
    assertThat(lateViruses()).isEqualTo("1");
    assertThat(one("SELECT virus_found_at IS NOT NULL FROM core.incoming_file")).isEqualTo("t");
    assertThat(statusOf(by)).isEqualTo("READY_TO_SEND");
    by.press("/look").then().statusCode(200);
    assertThat(by.see().jsonPath().getString("refused")).isNull();
  }

  /** One that nobody confirmed was never the practice's, whenever the scanner says it. */
  @Test
  void aVirusInAScanThatWasReplacedTellsNobody() {
    var by = waiting();
    var file = papers.ready(by);
    added(by);
    papers.say(file, "THREATS_FOUND");
    scans.runDue();
    assertThat(lateViruses()).isEqualTo("0");
    assertThat(by.see().jsonPath().getString("refused")).isNull();
  }

  // NOT_CONFIRMED

  /** Also when nothing has cleaned up yet. */
  @Test
  void aScanThatNobodyConfirmsEndsAfterADay() {
    var by = waiting();
    var version = SignedPapers.print(by);
    var file = papers.ready(by);
    clock.forward(Duration.ofDays(1).minusMillis(1));
    by = papers.desk(practice, by.request(), staff);
    by.press("/look").then().statusCode(200);
    clock.forward(Duration.ofMillis(1));
    assertRefused(by.press("/look"), 404, "not-found");
    assertRefused(by.post("/confirm", papers.typed(file, version)), 409, "files-changed");
    assertNotConfirmed(by, file);

    removals.runDue();
    assertThat(scanState(file)).isEqualTo("REMOVING");
    assertThat(by.see().jsonPath().getMap("$"))
        .containsEntry("file", null)
        .containsEntry("keptUntil", null);
    clock.forward(Duration.ofHours(2));
    removals.runDue();
    assertThat(uploads.count()).isZero();
    assertThat(statusOf(by)).isEqualTo("WAITING_FOR_SIGNATURE");
  }

  // CLOSED_MEANWHILE

  /** At once, and not when the clean-up comes. Of the whole pack, only its own goes. */
  @ParameterizedTest
  @ValueSource(strings = {"withdraw", "close", "screen", "correct"})
  void aScanGoesWithTheLastChanceToConfirmIt(String how) {
    var pack = prepared(patient(), harbour, hill);
    var by = desk(pack, harbour);
    var other = desk(pack, hill);
    var version = SignedPapers.print(by);
    var file = papers.ready(by);
    var unfinished = added(other);
    switch (how) {
      case "screen" -> requests.sign(practice.withPack(pack), How.DRAWN);
      case "correct" -> correct(pack, patient(), hill).then().statusCode(200);
      default -> assertDone(end(by, how));
    }
    assertThat(scanState(file)).isEqualTo("REMOVING");
    assertThat(scanState(unfinished)).isEqualTo(how.equals("screen") ? "REMOVING" : "UPLOADING");
    assertRefused(
        by.post("/confirm", papers.typed(file, version)),
        409,
        how.equals("screen") ? "form-signed" : "request-changed");
    assertRefused(add(by, "scan.pdf", 5), 409, "files-closed");
    assertRefused(by.press("/look"), 404, "not-found");
    assertNoPaper();
  }

  private void assertNoPaper() {
    assertThat(one("SELECT count(*) FROM transfers.paper_form")).isEqualTo("0");
  }

  /** Every step asks again whether the Request still waits. */
  @ParameterizedTest
  @EnumSource(
      value = Question.class,
      names = {"PARTS", "COMPLETE"})
  void aRequestThatEndsWhileTheStoreIsAskedGetsNoScan(Question question) {
    var by = waiting();
    var file = added(by);
    papers.send(by, file, SignedPapers.SCAN);
    uploads.after(question, () -> assertDone(end(by, "withdraw")));
    assertRefused(by.press("/files/" + file + "/finish"), 409, "files-closed");
    assertThat(scanState(file)).isEqualTo("REMOVING");
    assertThat(historyOf(by)).noneMatch(entry -> entry.startsWith("PAPER_FORM_ATTACHED"));
  }

  @Test
  void aRequestThatEndsWhileAPartIsSignedGetsNoAddress() {
    var by = waiting();
    var file = added(by);
    uploads.after(Question.START, () -> assertDone(end(by, "withdraw")));
    assertRefused(
        by.post("/files/" + file + "/part", Map.of("number", 1, "checksum", "00".repeat(32))),
        409,
        "files-closed");
  }

  /** Whoever presses twice attached it once. */
  @Test
  void aScanIsAttachedOnce() {
    var by = waiting();
    var file = papers.attach(by, SignedPapers.SCAN);
    assertDone(by.press("/files/" + file + "/finish"));
    var again =
        by.post(
            "/files/" + file + "/continue",
            Map.of(
                "parts",
                List.of(
                    Map.of(
                        "number",
                        1,
                        "checksum",
                        HexFormat.of().formatHex(TestUploads.sha256(SignedPapers.SCAN))))));
    again.then().statusCode(200);
    assertThat(again.jsonPath().getBoolean("whole")).isTrue();
    assertThat(historyOf(by)).containsExactly("PAPER_FORM_ATTACHED PERSON {}");
  }

  // TWO_ATTACH

  /** The second one takes the place of the first, and both see the same. */
  @Test
  void twoPeopleHaveOneScan() throws Exception {
    var by = waiting();
    var second = desk(by, colleague);
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.practice FOR UPDATE",
            () -> add(by, "scan.pdf", 5),
            () -> add(second, "scan.pdf", 5));
    answers.getFirst().get().then().statusCode(200);
    answers.getLast().get().then().statusCode(200);
    assertThat(
            helper.asAdministrator(
                "SELECT state FROM core.incoming_file ORDER BY (state = 'REMOVING')"))
        .containsExactly("UPLOADING", "REMOVING");
    var last = answers.getLast().get().jsonPath().getString("file");
    assertThat(by.see().jsonPath().getString("file.id")).isEqualTo(last);
    assertThat(second.see().jsonPath().getString("file.id")).isEqualTo(last);
  }

  @Test
  void aColleagueRemovesAScan() {
    var by = waiting();
    var file = papers.ready(by);
    assertDone(desk(by, colleague).press("/files/" + file + "/remove"));
    assertDone(by.press("/files/" + file + "/remove"));
    assertThat(scanState(file)).isEqualTo("REMOVING");
    assertThat(by.see().jsonPath().getMap("$")).containsEntry("file", null);
  }

  // LIMIT

  /** Two people together, and each that was replaced counts. */
  @Test
  void twentyScansOfOneRequestInADay() {
    var pack = prepared(patient(), harbour, hill);
    var by = desk(pack, harbour);
    var second = desk(by, colleague);
    String last = null;
    for (var number = 1; number <= 20; number++) {
      last = added(number % 2 == 0 ? by : second);
      clock.forward(Duration.ofSeconds(1));
    }
    var refused = add(by, "scan.pdf", 5);
    assertRefused(refused, 429, "upload-limit");
    assertThat(refused.jsonPath().getString("nextAt")).isEqualTo("2026-12-25T01:00:00Z");
    assertThat(scanState(last)).isEqualTo("UPLOADING");
    added(desk(pack, hill));
  }

  /** Scans never use up what the Old Practice can send for the same Request. */
  @Test
  void scansAndRecordsAreCountedApart() {
    var by = waiting();
    starts(by, "RECORD", 200);
    papers.sign(by);
    helper.asAdministrator("DELETE FROM core.upload_start");
    starts(by, "PAPER_FORM", 200);
    helper.asAdministrator("INSERT INTO core.setting VALUES ('upload.files-per-day', 50)");
    var opened = openedThere(by, harbour);
    opened
        .post(
            "/files/add",
            Map.of("press", UUID.randomUUID(), "name", "Record.pdf", "size", 5, "modified", 1))
        .then()
        .statusCode(200);
  }

  private void starts(Desk by, String purpose, int count) {
    helper.asAdministrator(
        """
        INSERT INTO core.upload_start (id, subject_id, press, size, started_at, purpose, practice_id)
          SELECT gen_random_uuid(), '%s', gen_random_uuid(), 5, '%s', '%s', '%s'
          FROM generate_series(1, %d)\
        """
            .formatted(by.request(), clock.instant(), purpose, practice.id(), count));
  }

  /** A scan that waits helps with nothing, whichever way somebody sends. */
  @Test
  void nothingIsSentWithAScanThatNobodyConfirmed() {
    var by = waiting();
    SignedPapers.print(by);
    papers.ready(by);
    for (var way : List.of("send", "send-again")) {
      var answer =
          postIn(
              session,
              base() + "/requests/" + by.request() + "/" + way,
              Map.of(
                  "pressedBy",
                  staff.email(),
                  "address",
                  one("SELECT address FROM transfers.directory_address LIMIT 1"),
                  "urgent",
                  false,
                  "version",
                  0));
      assertRefused(answer, 409, "request-changed");
    }
    assertThat(statusOf(by)).isEqualTo("WAITING_FOR_SIGNATURE");
  }

  /** No name of a file, a signer or a helper is kept of anything that was refused. */
  @Test
  void whatWasRefusedIsWrittenNowhere() {
    var by = waiting();
    var version = SignedPapers.print(by);
    var file = papers.ready(by, "Something".getBytes(StandardCharsets.UTF_8));
    var typed = papers.typed(file, version);
    typed.put("signed", false);
    typed.put("helper", "Hal Refusedhelper");
    assertRefused(by.post("/confirm", typed), 422, "paper-wrong");
    typed.remove("helper");
    typed.put("signer", SignedPapers.signer());
    assertRefused(by.post("/confirm", typed), 409, "request-changed");
    assertThat(helper.placesOf("Refusedhelper")).isEmpty();
    assertThat(helper.placesOf(SignedPapers.SIGNER)).isEmpty();
    assertThat(helper.placesOf(SignedPapers.SIGNER_EMAIL)).isEmpty();
  }
}
