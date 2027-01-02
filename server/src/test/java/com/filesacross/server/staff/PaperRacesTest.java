package com.filesacross.server.staff;

import static com.filesacross.server.testing.DoubleEntries.decide;
import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.server.testing.OpenedRequests.How;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.SignedPapers;
import com.filesacross.server.testing.SignedPapers.Desk;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.StoredFiles;
import com.filesacross.server.testing.TestPapers.Question;
import com.filesacross.server.testing.TestUploads;
import com.filesacross.transfers.requests.EntryMoves;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What happens while a scan is copied, which can take half a minute, and when the store of the
 * scans fails (Story 4.11). Nobody is held meanwhile, so everything is asked again afterwards.
 */
@ServerTest
class PaperRacesTest extends PaperCase {

  private static final String PRACTICE_LOCK = "SELECT 1 FROM core.practice FOR UPDATE";

  /**
   * A signature on a screen takes the practice twice, before and after its file is stored. Only the
   * second time it needs the Requests too, and waits for them with the practice in its hands.
   */
  private static final String LAST_STEP_LOCK = "SELECT 1 FROM transfers.request FOR UPDATE";

  @Inject CleanUp cleanUp;
  @Inject EntryMoves moves;
  @Inject TestUploads uploads;

  private UUID pack;
  private Desk by;
  private Map<String, Object> typed;
  private String file;

  /** Everything is right, and only the last press is left. */
  private void readyToConfirm() {
    pack = prepared(patient(), harbour, hill);
    by = desk(pack, harbour);
    typed = ready(by);
    file = typed.get("file").toString();
  }

  private Map<String, Object> ready(Desk of) {
    var version = SignedPapers.print(of);
    return papers.typed(papers.ready(of), version);
  }

  private Response confirm() {
    return by.post("/confirm", typed);
  }

  private void assertNoPaper() {
    assertThat(one("SELECT count(*) FROM transfers.paper_form")).isEqualTo("0");
    assertThat(
            one(
                "SELECT count(*) FROM core.stored_file WHERE purpose = 'PAPER_FORM' AND state = 'STORED'"))
        .isEqualTo("0");
    assertThat(historyOf(by)).noneMatch(entry -> entry.startsWith("PAPER_FORM_CONFIRMED"));
  }

  // Asked again after the copy

  /** What was true before the scan was copied, and isn't any more. */
  enum Meanwhile {
    CORRECTED(409, "paper-version"),
    WITHDRAWN(409, "request-changed"),
    LEFT_OUT(409, "request-changed"),
    SIGNED_ON_SCREEN(409, "form-signed"),
    SCAN_REPLACED(409, "files-changed"),
    SCAN_EXPIRED(409, "files-changed"),
    PERSON_REMOVED(401, "not-signed-in"),
    PRACTICE_SUSPENDED(403, "practice-suspended"),
    REJECTED(409, "entry-rejected");

    private final int status;
    private final String code;

    Meanwhile(int status, String code) {
      this.status = status;
      this.code = code;
    }
  }

  @ParameterizedTest
  @EnumSource(Meanwhile.class)
  void whatChangesWhileTheScanIsCopiedCounts(Meanwhile what) {
    readyToConfirm();
    store.after(
        Question.KEEP,
        () -> {
          switch (what) {
            case CORRECTED ->
                correct(pack, patient("phone", "0491 570 156"), harbour, hill)
                    .then()
                    .statusCode(200);
            case WITHDRAWN -> assertDone(end(by, "withdraw"));
            case LEFT_OUT -> correct(pack, patient(), hill).then().statusCode(200);
            case SIGNED_ON_SCREEN -> requests.sign(practice.withPack(pack), How.DRAWN);
            case SCAN_REPLACED ->
                desk(by, colleague)
                    .post("/files/add", SignedPapers.file("scan.pdf", 5))
                    .then()
                    .statusCode(200);
            case SCAN_EXPIRED ->
                helper.asAdministrator(
                    "UPDATE core.incoming_file SET delete_at = '%s'".formatted(clock.instant()));
            case PERSON_REMOVED ->
                helper.asAdministrator(
                    "UPDATE core.person SET removed_at = now() WHERE id = '%s'"
                        .formatted(staff.id()));
            case PRACTICE_SUSPENDED -> practices.suspend(practice);
            case REJECTED ->
                helper.asAdministrator(
                    "SET session_replication_role = replica; UPDATE transfers.directory_entry SET"
                        + " needs_approval = true, is_rejected = true WHERE id = '"
                        + harbour
                        + "'; SET session_replication_role = DEFAULT");
          }
        });
    assertRefused(confirm(), what.status, what.code);
    assertThat(store.asked()).contains(Question.KEEP);
    assertNoPaper();
    removedLater(0);
  }

  /** The clean-up removes what was copied for nothing. */
  private void removedLater(int left) {
    clock.forward(Duration.ofMinutes(61));
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
    assertThat(one("SELECT count(*) FROM core.stored_file WHERE purpose = 'PAPER_FORM'"))
        .isEqualTo("" + left);
    var signed = one("SELECT count(*) FROM core.stored_file WHERE purpose = 'SIGNED_FORM'");
    assertThat(StoredFiles.names()).hasSize(left + Integer.parseInt(signed));
  }

  // BOTH_AT_ONCE

  /** The signature of the form as it is open now. */
  private Callable<Response> signingOnScreen() {
    var open = practice.withPack(pack);
    var cookie = SignInHelper.VISITOR + "=" + practices.openForm(open);
    var path = "/api/visitor/forms/" + open.openForm();
    var says = Sites.on(VISITOR_HOST).header("Cookie", cookie).get(path);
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
    return () ->
        Sites.on(VISITOR_HOST)
            .header("Origin", VISITOR_ORIGIN)
            .header("Cookie", cookie)
            .contentType("application/json")
            .body(signature)
            .post(path + "/sign");
  }

  /**
   * Both wait for the practice at the same moment, after the scan was copied, in both orders. One
   * Request never has two forms.
   */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theLastStepBesideASignatureOnAScreen(boolean isPaperFirst) throws Exception {
    readyToConfirm();
    var signs = signingOnScreen();
    var confirms = pausedAfterTheCopy();
    var answers =
        isPaperFirst
            ? helper.whileLocked(PRACTICE_LOCK, confirms, signs)
            : helper.whileLocked(LAST_STEP_LOCK, signs, confirms);
    var onPaper = answers.get(isPaperFirst ? 0 : 1).get();
    var onScreen = answers.get(isPaperFirst ? 1 : 0).get();
    var other = desk(pack, hill);
    if (isPaperFirst) {
      assertDone(onPaper);
      assertThat(onScreen.statusCode()).isGreaterThanOrEqualTo(400);
      assertThat(statusOf(other)).isEqualTo("WAITING_FOR_SIGNATURE");
      assertThat(one("SELECT count(*) FROM transfers.signed_form")).isEqualTo("0");
      assertThat(one("SELECT count(*) FROM transfers.signed_recipient")).isEqualTo("0");
      removedLater(1);
    } else {
      assertRefused(onPaper, 409, "form-signed");
      assertDone(onScreen);
      assertThat(statusOf(other)).isEqualTo("READY_TO_SEND");
      assertThat(one("SELECT count(*) FROM transfers.signed_recipient")).isEqualTo("2");
      assertNoPaper();
      removedLater(0);
    }
    assertThat(statusOf(by)).isEqualTo("READY_TO_SEND");
  }

  /** A confirmation that has copied its scan already, and goes on when it is called. */
  private Callable<Response> pausedAfterTheCopy() throws InterruptedException {
    var isCopied = new CountDownLatch(1);
    var goesOn = new CountDownLatch(1);
    store.after(
        Question.KEEP,
        () -> {
          isCopied.countDown();
          try {
            goesOn.await(60, TimeUnit.SECONDS);
          } catch (InterruptedException e) {
            throw new IllegalStateException(e);
          }
        });
    var answer = CompletableFuture.supplyAsync(this::confirm);
    assertThat(isCopied.await(60, TimeUnit.SECONDS)).isTrue();
    return () -> {
      goesOn.countDown();
      return answer.get();
    };
  }

  /** Two Requests of one form, by two people. Neither stops the other. */
  @Test
  void twoPapersOfOneFormAtTheSameMoment() throws Exception {
    readyToConfirm();
    var other = desk(desk(pack, hill), colleague);
    var ofOther = ready(other);
    var answers =
        helper.whileLocked(PRACTICE_LOCK, this::confirm, () -> other.post("/confirm", ofOther));
    assertDone(answers.getFirst().get());
    assertDone(answers.getLast().get());
    assertThat(statusOf(by)).isEqualTo("READY_TO_SEND");
    assertThat(statusOf(other)).isEqualTo("READY_TO_SEND");
    assertThat(one("SELECT count(DISTINCT file_id) FROM transfers.paper_form")).isEqualTo("2");
  }

  /** TWO_ATTACH: the second one is told to try again, and then sees the first. */
  @Test
  void whoeverConfirmsTheSameScanAtThatMomentTriesAgain() {
    readyToConfirm();
    var second = desk(by, colleague);
    second.press("/look").then().statusCode(200);
    var meanwhile = new ArrayList<Response>();
    store.before(Question.SUM, () -> meanwhile.add(second.post("/confirm", typed)));
    assertDone(confirm());
    assertRefused(meanwhile.getFirst(), 503, "temporarily-unavailable");
    assertRefused(second.post("/confirm", typed), 409, "request-changed");
    assertThat(page(second).getString("paperForm.by")).isEqualTo("Invented Person " + staff.id());
    assertThat(one("SELECT count(*) FROM transfers.paper_form")).isEqualTo("1");
  }

  // A decision about the Old Practice

  /**
   * No lock is taken on the entry. Whoever decides first, nothing is sent to one that wasn't
   * accepted, and one that was merged moves with its paper.
   */
  @ParameterizedTest
  @CsvSource({"REJECTED, true", "REJECTED, false", "SAME, true", "SAME, false"})
  void aDecisionBesideTheConfirmation(String decision, boolean isDecidedFirst) {
    var superAdmin = helper.signedIn(helper.account());
    var staying = entries.add(practice, "Middle Invented Clinic", false);
    practices.confirmAddress(practice, staying);
    var waiting = entries.add(both.other(), "Middle Inv. Medical", true);
    pack = prepared(patient(), waiting);
    by = desk(pack, waiting);
    typed = ready(by);
    file = typed.get("file").toString();
    Runnable decides =
        () ->
            assertDone(
                decide(
                    superAdmin,
                    waiting,
                    decision,
                    decision.equals("SAME") ? staying : null,
                    staying));
    if (isDecidedFirst) {
      store.after(Question.KEEP, decides);
    }
    var answer = confirm();
    if (isDecidedFirst && decision.equals("REJECTED")) {
      assertRefused(answer, 409, "entry-rejected");
      assertNotConfirmed(by, file);
      return;
    }
    assertDone(answer);
    if (!isDecidedFirst) {
      decides.run();
    }
    moves.runDue();
    assertThat(statusOf(by)).isEqualTo("READY_TO_SEND");
    if (decision.equals("REJECTED")) {
      assertThat(page(by).getList("sending.missing")).containsExactly("REJECTED");
      return;
    }
    assertThat(
            one(
                "SELECT entry_id || ' ' || named_as FROM transfers.request WHERE id = '%s'",
                by.request()))
        .isEqualTo(staying + " " + waiting);
    assertThat(page(by).getList("sending.missing")).isEmpty();
  }

  /**
   * It was printed for the entry that is gone, and nobody has signed yet. So it says too little.
   */
  @Test
  void aPaperForAnEntryThatWasMergedIsPrintedAgain() {
    var superAdmin = helper.signedIn(helper.account());
    var staying = entries.add(practice, "Middle Invented Clinic", false);
    var waiting = entries.add(both.other(), "Middle Inv. Medical", true);
    pack = prepared(patient(), waiting);
    by = desk(pack, waiting);
    typed = ready(by);
    file = typed.get("file").toString();
    store.after(
        Question.KEEP,
        () -> {
          assertDone(decide(superAdmin, waiting, "SAME", staying, staying));
          moves.runDue();
        });
    var refused = confirm();
    assertRefused(refused, 409, "paper-version");
    assertThat(refused.jsonPath().getString("why")).isEqualTo("DETAILS_CHANGED");
    assertNotConfirmed(by, file);
    typed.put("version", SignedPapers.print(by));
    assertThat(typed).containsEntry("version", 2);
    assertDone(confirm());
  }

  // STORE_AWAY

  /** Nothing was confirmed, the scan is still there, and the same press works afterwards. */
  @ParameterizedTest
  @EnumSource(
      value = Question.class,
      names = {"SUM", "KEEP"})
  void whenTheStoreFailsTheSamePressWorksLater(Question question) {
    for (var isBefore : List.of(true, false)) {
      readyToConfirmAnother(isBefore);
      Runnable fails =
          () -> {
            throw new TemporarilyUnavailableException("Invented");
          };
      if (isBefore) {
        store.before(question, fails);
      } else {
        store.after(question, fails);
      }
      assertRefused(confirm(), 503, "temporarily-unavailable");
      assertNotConfirmed(by, file);
      assertDone(confirm());
      assertThat(statusOf(by)).isEqualTo("READY_TO_SEND");
      removedLater(1);
      helper.asAdministrator("TRUNCATE transfers.paper_form CASCADE");
      helper.asAdministrator("DELETE FROM core.stored_file");
      StoredFiles.clear();
      helper.asAdministrator("TRUNCATE core.history");
    }
  }

  private void readyToConfirmAnother(boolean isFirst) {
    signInAgain();
    pack = prepared(patient("name", isFirst ? NAME : "Zora Invented-Second"), harbour);
    by = papers.desk(practice, requestOf(pack, harbour), staff);
    typed = ready(by);
    file = typed.get("file").toString();
  }

  /** The bytes under that name are other ones than those that were checked. */
  @Test
  void aScanThatIsAnotherOneByNowIsNeverConfirmed() {
    readyToConfirm();
    uploads.exchange(
        UUID.fromString(one("SELECT stored_name FROM core.incoming_file WHERE id = '%s'", file)),
        SignedPapers.SCAN.length,
        "another");
    assertRefused(confirm(), 503, "temporarily-unavailable");
    assertRefused(by.press("/look"), 404, "not-found");
    assertNotConfirmed(by, file);
  }

  @Test
  void whileTheStoreIsAwayNothingIsOpenedOrRecorded() {
    readyToConfirm();
    var before = historyOf(by);
    var openings = one("SELECT count(*) FROM transfers.request_opening");
    store.goDown();
    assertRefused(by.press("/look"), 503, "temporarily-unavailable");
    assertRefused(confirm(), 503, "temporarily-unavailable");
    assertThat(historyOf(by)).isEqualTo(before);
    assertThat(one("SELECT count(*) FROM transfers.request_opening")).isEqualTo(openings);
    store.comeBack();
    by.press("/look").then().statusCode(200);
  }

  /** Whoever was removed, or whose scan was replaced, while it came from the store. */
  @ParameterizedTest
  @CsvSource({"REMOVED, 401, not-signed-in", "REPLACED, 404, not-found"})
  void whatIsNotOpenedIsClosedAgain(String what, int status, String code) {
    readyToConfirm();
    var before = historyOf(by);
    store.after(
        Question.ARRIVED,
        () -> {
          if (what.equals("REMOVED")) {
            helper.asAdministrator(
                "UPDATE core.person SET removed_at = now() WHERE id = '%s'".formatted(staff.id()));
          } else {
            desk(by, colleague)
                .post("/files/add", SignedPapers.file("scan.pdf", 5))
                .then()
                .statusCode(200);
          }
        });
    assertRefused(by.press("/look"), status, code);
    assertThat(store.opened()).isEmpty();
    assertThat(historyOf(by)).isEqualTo(before);
  }

  /** No transaction waits for the store, so nobody of the practice waits either. */
  @Test
  void noTransactionIsOpenWhileTheStoreIsAsked() {
    readyToConfirm();
    var open = new ArrayList<String>();
    for (var question : Question.values()) {
      store.before(
          question,
          () ->
              open.add(
                  one(
                      """
                      SELECT count(*) FROM pg_stat_activity WHERE usename = 'filesacross_app'
                        AND state <> 'idle' AND pid <> pg_backend_pid()\
                      """)));
    }
    by.press("/look").then().statusCode(200);
    assertDone(confirm());
    by.press("/look").then().statusCode(200);
    assertThat(open).hasSize(Question.values().length).containsOnly("0");
  }

  /** As for every file that is kept. The page says that it can be tried again later. */
  @Test
  void copiesThatFailedCountForAnHour() {
    readyToConfirm();
    helper.asAdministrator("INSERT INTO core.setting VALUES ('unfinished-file.per-subject', 5)");
    for (var time = 0; time < 5; time++) {
      store.after(
          Question.KEEP,
          () -> {
            throw new TemporarilyUnavailableException("Invented");
          });
      assertRefused(confirm(), 503, "temporarily-unavailable");
    }
    // Now the store would work.
    assertRefused(confirm(), 503, "temporarily-unavailable");
    assertNotConfirmed(by, file);
    clock.forward(Duration.ofMinutes(61));
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
    by = papers.desk(practice, by.request(), staff);
    assertDone(confirm());
  }

  // The database, without the program

  /** What each of them refuses, one after the other, and nothing else of it is wrong. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE transfers.signing_pack SET frozen_at = NULL",
        "UPDATE transfers.signing_pack SET signed_at = now(), frozen_at = now()",
        "UPDATE transfers.signing_pack SET someone_else_signs = true",
        "UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'WITHDRAWN', sign_by = NULL",
        "UPDATE transfers.request SET entry_id = '%2$s'",
        """
        INSERT INTO transfers.paper_print (id, practice_id, request_id, number, entry_id,
            fingerprint, words, first_printed_at, printed_by)
          SELECT gen_random_uuid(), practice_id, request_id, 2, entry_id, 'b', 1, now(), printed_by
          FROM transfers.paper_print\
        """,
        "UPDATE core.stored_file SET state = 'STORING', delete_at = now()",
        "UPDATE core.stored_file SET purpose = 'RECEIPT'",
        "UPDATE core.stored_file SET subject_id = gen_random_uuid()"
      })
  void theDatabaseTakesNoFormForARequestThatDoesNotWaitForIt(String wrong) {
    pack = prepared(patient(), harbour);
    by = desk(pack, harbour);
    SignedPapers.print(by);
    helper.asAdministrator(
        """
        UPDATE transfers.signing_pack SET frozen_at = now() WHERE id = '%1$s';
        INSERT INTO core.stored_file (id, purpose, subject_id, stored_name, hash, size, made_at,
            state, practice_id)
          VALUES (gen_random_uuid(), 'PAPER_FORM', '%2$s', gen_random_uuid(), sha256('a'), 1, now(),
            'STORED', '%3$s')\
        """
            .formatted(pack, by.request(), practice.id()));
    var add =
        """
        INSERT INTO transfers.paper_form (request_id, practice_id, print_id, file_id, kind,
            signed_on, confirmed_by, confirmed_at)
          SELECT n.request_id, n.practice_id, n.id, f.id, 'PDF', '2026-12-24', n.printed_by, now()
          FROM transfers.paper_print n, core.stored_file f WHERE n.number = 1\
        """;
    // Every other thing is right, and it is taken back.
    assertThatThrownBy(() ->
            helper.asAdministrator(
                "DO $$ BEGIN " + add + "; RAISE EXCEPTION 'It was taken'; END $$"))
        .hasStackTraceContaining("It was taken");
    helper.asAdministrator(
        "SET session_replication_role = replica; "
            + wrong.formatted(pack, hill)
            + "; SET session_replication_role = DEFAULT");
    assertThatThrownBy(() -> helper.asAdministrator(add))
        .hasStackTraceContaining("Only a Request that waits for a signature gets a form on paper");
    assertThat(one("SELECT count(*) FROM transfers.paper_form")).isEqualTo("0");
  }

  /** A signature on a screen never names one that has its paper, and a scan is no signature. */
  @Test
  void theDatabaseAsksForOneSignatureOfEachRequest() {
    readyToConfirm();
    var other = desk(pack, hill);
    assertDone(confirm());
    helper.asAdministrator("UPDATE transfers.signing_pack SET signed_at = now()");
    helper.asAdministrator(
        "SET session_replication_role = replica; UPDATE transfers.request SET status ="
            + " 'WAITING_FOR_SIGNATURE' WHERE id = '"
            + by.request()
            + "'; SET session_replication_role = DEFAULT");
    var names =
        """
        INSERT INTO transfers.signed_recipient (pack_id, entry_id, practice_id)
          SELECT pack_id, entry_id, practice_id FROM transfers.request WHERE id = '%s'\
        """;
    assertThatThrownBy(() -> helper.asAdministrator(names.formatted(by.request())))
        .hasStackTraceContaining("Only a signature names an Old Practice");

    papers.ready(papers.desk(both.one(), anotherPack(), staff));
    // Also when the table of the status would allow it. An error undoes all three.
    var sets =
        """
        ALTER TABLE transfers.request DISABLE TRIGGER check_status;
        UPDATE transfers.request SET status = '%s', sent_to = 'a@old.example',
          sent_mark = gen_random_uuid() WHERE id = '%s';
        ALTER TABLE transfers.request ENABLE TRIGGER check_status\
        """;
    for (var status : List.of("READY_TO_SEND", "SENT")) {
      for (var request : List.of(other.request(), anotherRequest)) {
        assertThatThrownBy(() -> helper.asAdministrator(sets.formatted(status, request)))
            .hasStackTraceContaining("Only a Request with a signature can be sent");
      }
    }
    // That one waits for the signature on the screen, which is there.
    helper.asAdministrator(names.formatted(other.request()));
    helper.asAdministrator(
        "UPDATE transfers.request SET status = 'READY_TO_SEND' WHERE id = '%s'"
            .formatted(other.request()));
  }

  private String anotherRequest;

  private String anotherPack() {
    anotherRequest =
        requestOf(prepared(patient("name", remember("Zora Invented-Second")), river), river);
    return anotherRequest;
  }

  /** What is in the evidence isn't what was confirmed, so nobody sees it. */
  @Test
  void aFormThatWasChangedIsShownToNobody() {
    helper.finishSetUp(helper.newLink());
    pack = prepared(patient(), harbour);
    by = desk(pack, harbour);
    papers.sign(by);
    var name = one("SELECT stored_name FROM core.stored_file");
    var other = new String(SignedPapers.SCAN, StandardCharsets.UTF_8).replace('A', 'B');
    StoredFiles.put(name, other.getBytes(StandardCharsets.UTF_8));
    var openings = one("SELECT count(*) FROM transfers.request_opening");
    var before = historyOf(by);

    assertRefused(by.press("/look"), 409, "signed-form-changed");
    assertRefused(by.press("/look"), 409, "signed-form-changed");
    assertThat(store.asked().stream().filter(Question.KEPT::equals)).hasSize(1);
    assertThat(historyOf(by)).startsWith(before.toArray(String[]::new)).hasSize(before.size() + 1);
    assertThat(historyOf(by).getLast()).startsWith("SIGNED_FORM_CHANGED PERSON");
    assertThat(one("SELECT count(*) FROM transfers.request_opening")).isEqualTo(openings);
    assertThat(helper.asAdministrator("SELECT template FROM core.email WHERE file_id IS NOT NULL"))
        .containsExactly("FILE_CHANGED");

    StoredFiles.put(name, SignedPapers.SCAN);
    clock.forward(Duration.ofMinutes(1));
    assertThat(by.press("/look").asByteArray()).isEqualTo(SignedPapers.SCAN);
  }

  /** What an answer could say, for the signer of a paper too: only once it is there. */
  @Test
  void aCheckOfASignerNeedsAPaper() {
    pack = prepared(patient("someoneElseSigns", "true"), harbour);
    by = desk(pack, harbour);
    var check = base() + "/requests/" + by.request() + "/paper-form/signer-check";
    var body = Map.of("typedBy", staff.email(), "version", 0, "seen", "An invented licence");
    assertRefused(postIn(session, check, body), 404, "not-found");
    papers.sign(by);
    postIn(session, check, body).then().statusCode(200);
    postIn(session, check, body).then().statusCode(200);
    assertRefused(
        postIn(
            session,
            check,
            Map.of("typedBy", staff.email(), "version", 0, "seen", "Another licence")),
        409,
        "signer-check-changed");
  }
}
