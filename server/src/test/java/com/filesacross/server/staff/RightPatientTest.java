package com.filesacross.server.staff;

import static com.filesacross.server.testing.ReceivedFiles.CLINIC;
import static com.filesacross.server.testing.ReceivedFiles.INBOX;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.TestUploads.sha256;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.SendingAddress;
import com.filesacross.core.files.FilePurpose.Place;
import com.filesacross.core.files.FileStore;
import com.filesacross.core.files.FileVault;
import com.filesacross.core.files.RemovalWork;
import com.filesacross.core.files.ScanWork;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.outside.OutsideLog;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.PersonEmails;
import com.filesacross.server.testing.ReceivedFiles;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.StoredFiles;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestRecords;
import com.filesacross.server.testing.TestRecords.Crash;
import com.filesacross.server.testing.TestSender;
import com.filesacross.server.testing.TestUploads;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.DeletionWarnings;
import com.filesacross.transfers.requests.DeliveryReceipts;
import com.filesacross.transfers.requests.Receipts;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.RightPatient;
import com.filesacross.transfers.requests.Status;
import com.filesacross.transfers.requests.StatusRefusedException;
import com.filesacross.transfers.requests.StatusTable;
import com.filesacross.transfers.requests.UnconfirmedRecords;
import io.quarkus.test.junit.QuarkusMock;
import io.restassured.response.Response;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.util.PSQLException;

/**
 * Somebody confirms that all files belong to the right Patient, and then every copy is deleted
 * (Story 4.8, FR-26, FR-19). S3 itself isn't here: a store of these tests takes its place.
 */
@ServerTest
class RightPatientTest {

  private static final String STATUS = "REQUEST_STATUS_CHANGED";
  private static final String CONFIRMED = "RECEIVED_FILES_CONFIRMED";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TestUploads store;
  @Inject TestRecords records;
  @Inject TestSender sender;
  @Inject TwoPractices practices;
  @Inject ReceivedFiles all;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject RemovalWork removals;
  @Inject UnconfirmedRecords unconfirmed;
  @Inject ScanWork scans;
  @Inject DeletionWarnings warnings;
  @Inject History events;
  @Inject OutsideLog log;
  @Inject Gate gate;
  @Inject EmailWorker emails;
  @Inject PersonEmails people;
  @Inject FileStore evidence;
  @Inject Outbox outbox;
  @Inject EmailSender sending;
  @Inject SendingAddress from;
  @Inject UploadLinks links;
  @Inject @Any Instance<ModuleEmails> modules;

  @BeforeEach
  void anOpenedRequest() {
    all.begin();
  }

  @AfterEach
  void nobodyAndNoFileIsNamed() {
    all.end();
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
    assertThat(answer.asString()).doesNotContain("store.example", "ending.pdf", "Zoë");
  }

  private static final String RECEIPTS = "transfers.receipt WHERE kind = 'DELIVERY'";

  /** All of it, and once. */
  private void assertConfirmed(List<String> files, int confirmed) {
    assertThat(all.status()).isEqualTo("COMPLETE");
    assertThat(files)
        .allSatisfy(file ->
            assertThat(all.of(file, "state, name IS NULL, removing_since IS NOT NULL"))
                .isIn("REMOVING t t", ""));
    assertThat(all.history(CONFIRMED))
        .containsExactly(
            CONFIRMED
                + " PERSON {\"FILES\": %d, \"NUMBER\": %d}"
                    .formatted(confirmed, files.size() - confirmed));
    assertThat(all.history(STATUS)).filteredOn(line -> line.contains("COMPLETE")).hasSize(1);
    assertThat(all.count(RECEIPTS)).isEqualTo("1");
    assertThat(
            all.count(
                "core.stored_file s JOIN transfers.receipt r ON r.file_id = s.id"
                    + " WHERE r.kind = 'DELIVERY' AND s.state = 'STORED'"))
        .isEqualTo("1");
    assertThat(all.count("core.email WHERE template = 'DELIVERY_RECEIPT'")).isEqualTo("1");
    assertThat(all.count("core.email WHERE template = 'DELIVERY_RECEIPT_COPY'")).isEqualTo("1");
  }

  /** Every file can still be downloaded, and nothing says that anybody confirmed anything. */
  private void assertNothingHappened(List<String> files) {
    assertThat(files)
        .allSatisfy(file -> assertThat(all.of(file, "state, name IS NULL")).isEqualTo("PASSED f"));
    assertThat(all.history(CONFIRMED)).isEmpty();
    assertThat(all.history(STATUS)).noneMatch(line -> line.contains("COMPLETE"));
    assertThat(all.outside()).isEmpty();
    assertThat(all.count(RECEIPTS)).isEqualTo("0");
    assertThat(all.count("core.email WHERE template LIKE 'DELIVERY_RECEIPT%'")).isEqualTo("0");
    assertThat(records.removed()).isEmpty();
  }

  private RightPatient with(FileVault vault) {
    return new RightPatient(
        transactions,
        lifecycle,
        new DeliveryReceipts(new Receipts(outbox, links, vault, events, clock), outbox),
        warnings,
        events,
        log,
        clock);
  }

  private void confirmWith(RightPatient one, List<String> files) {
    one.confirm(
        PracticeScope.of(all.practice().id()),
        SignedIn.helping(all.admin().id(), all.session(), null),
        UUID.fromString(all.opened().request()),
        new RightPatient.Shown(
            UUID.fromString(all.deliveryOf(files.getFirst())),
            files.stream().map(UUID::fromString).collect(Collectors.toSet()),
            Set.of(),
            null));
  }

  // RIGHT

  @ParameterizedTest
  @ValueSource(ints = {1, 3})
  void everyCopyGoesAndTheRestStays(int count) {
    var files = all.downloaded(count);
    var delivery = all.deliveryOf(files.getFirst());
    var before = StoredFiles.names();
    clock.forward(Duration.ofMinutes(5));
    all.confirm(files).then().statusCode(204);
    assertConfirmed(files, count);
    assertThat(all.outside()).containsExactly("FILES_CONFIRMED " + delivery);
    // At once, although every copy is still there.
    assertThat(records.names()).hasSize(count);
    files.forEach(file -> assertRefused(all.download(file), 404, "not-found"));

    all.remove();
    all.assertNoCopyIsLeft();
    // The Signed Form and the receipt of the sending are as they were, with one receipt more.
    assertThat(StoredFiles.names()).containsAll(before).hasSize(before.size() + 1);
    assertThat(helper.asAdministrator("SELECT kind FROM transfers.receipt ORDER BY kind"))
        .containsExactly("DELIVERY", "SENDING");
    assertThat(all.count("transfers.signed_form")).isNotEqualTo("0");
    all.signInAgain();
    var page = all.page();
    assertThat(page.getMap("signedForm")).isNotNull();
    assertThat(page.getList("history.event", String.class))
        .contains("FILES_RECEIVED", "FILE_DOWNLOADED", CONFIRMED, STATUS);
    assertThat(page.getList("rounds")).isEmpty();
    assertThat(page.getMap("received")).isNull();
    assertThat(page.getString("confirmed.by")).isNotBlank();
    assertThat(page.getString("confirmed.at")).isNotBlank();
    helper.asAdministrator("UPDATE core.person SET name = NULL");
    assertThat(all.page().getMap("confirmed")).containsOnlyKeys("at");
  }

  /** ROUNDS: what came at another time goes too, and each has its entry for a restore. */
  @Test
  void theFilesOfEveryTimeGoTogether() {
    var first = all.downloaded(2);
    clock.forward(Duration.ofDays(1));
    all.signInAgain();
    var later = all.laterRound(first.getFirst(), 2, true);
    var files = List.of(later, first.get(0), first.get(1));
    all.confirm(files).then().statusCode(204);
    assertConfirmed(files, 3);
    assertThat(all.outside())
        .containsExactlyInAnyOrder(
            "FILES_CONFIRMED " + all.deliveryOf(later),
            "FILES_CONFIRMED " + all.deliveryOf(first.getFirst()));
    assertThat(all.one("SELECT delivery_id FROM " + RECEIPTS)).isEqualTo(all.deliveryOf(later));
    all.remove();
    all.assertNoCopyIsLeft();
  }

  /** The newer ones had less time. What is left is what counts, for the page and for the "yes". */
  @Test
  void theOlderOnesCanBeConfirmedAfterTheNewerOnesEnded() {
    var files = all.downloaded(2);
    emails.sendDue();
    var at = clock.instant();
    all.laterRound(files.getFirst(), 2, false, 7);
    all.workAt(at.plus(Duration.ofDays(6)));
    all.workAt(at.plus(Duration.ofDays(7)).plus(Duration.ofHours(1)));
    all.signInAgain();
    var page = all.page();
    assertThat(page.getInt("received.files")).isEqualTo(2);
    assertThat(page.getString("received.at")).isEqualTo(page.getString("rounds[0].receivedAt"));
    assertThat(page.getList("rounds.round", Integer.class)).containsExactly(1);
    assertThat(page.getList("ended.round", Integer.class)).containsExactly(2);
    assertThat(page.getList("ended.files", Integer.class)).containsExactly(1);
    all.confirm(files).then().statusCode(204);
    assertConfirmed(files, 2);
    assertThat(all.page().getList("ended")).isEmpty();
  }

  @Test
  void everybodyOfThePracticeMayConfirm() {
    var files = all.downloaded(1);
    var staff = practices.person(all.practice(), "STAFF");
    postIn(
            practices.sessionOf(staff),
            all.path(all.practice(), all.opened().request(), "right-patient"),
            all.press(staff, files))
        .then()
        .statusCode(204);
    assertConfirmed(files, 1);
  }

  // Refused, straight at the server

  @Test
  void whatNobodyDownloadedIsNamed() {
    var files = all.receive(3);
    all.download(files.get(1)).then().statusCode(200);
    var answer = all.confirm(files);
    assertRefused(answer, 409, "files-not-downloaded");
    assertThat(answer.jsonPath().getList("files", String.class))
        .containsExactlyInAnyOrder(files.get(0), files.get(2));
    assertNothingHappened(files);
    // Whoever asks with fewer hears that the page is old.
    assertRefused(all.confirm(files.subList(1, 2)), 409, "files-changed");
    assertNothingHappened(files);
  }

  /** NEWER: the page didn't show it, downloaded or not. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void newerFilesComeFirst(boolean isDownloaded) {
    var files = all.downloaded(2);
    var press = all.press(all.admin(), files);
    var later = all.laterRound(files.getFirst(), 2, isDownloaded);
    assertRefused(all.confirm(press), 409, "files-changed");
    assertNothingHappened(files);
    assertThat(all.stateOf(later)).isEqualTo("PASSED");
    assertThat(all.page().getList("rounds.round", Integer.class)).containsExactly(2, 1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"ONE_LESS", "ONE_MORE", "ANOTHER", "NONE", "WRONG_NEWEST", "OF_OTHER"})
  void onlyExactlyWhatIsThereCanBeConfirmed(String what) {
    var files = all.downloaded(2);
    var press = all.press(all.admin(), files);
    var sent = new ArrayList<>(files);
    switch (what) {
      case "ONE_LESS" -> sent.removeLast();
      case "ONE_MORE" -> sent.add(UUID.randomUUID().toString());
      case "ANOTHER" -> sent.set(1, UUID.randomUUID().toString());
      case "NONE" -> sent.clear();
      case "OF_OTHER" -> sent.set(1, all.receive(all.other(), 1).getFirst());
      default -> press.put("newest", UUID.randomUUID().toString());
    }
    press.put("files", sent);
    assertRefused(all.confirm(press), 409, "files-changed");
    assertNothingHappened(files);
  }

  /** NOT_RECEIVED. Also Complete, when nobody confirmed these. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "SENT",
        "OPENED",
        "CANNOT_UPLOAD",
        "REFUSED",
        "BEING_CHECKED",
        "NOT_COLLECTED",
        "COMPLETE",
        "CLOSED"
      })
  void onlyAtReceived(String status) {
    var files = all.downloaded(1);
    all.setStatus(status);
    assertRefused(all.confirm(files), 409, "request-changed");
    assertNothingHappened(files);
    assertThat(all.status()).isEqualTo(status);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "confirmed=",
        "confirmed=false",
        "newest=",
        "files=",
        "files=null",
        "blocked=",
        "blocked=null",
        "pressedBy="
      })
  void nothingIsTakenForGranted(String change) {
    var files = all.downloaded(1);
    var press = all.press(all.admin(), files);
    var parts = change.split("=", 2);
    switch (parts[1]) {
      case "" -> press.remove(parts[0]);
      case "false" -> press.put(parts[0], false);
      default -> press.put(parts[0], Collections.singletonList(null));
    }
    assertRefused(all.confirm(press), 400, "bad-request");
    assertNothingHappened(files);
  }

  // Blocked files

  /** Nobody can open it, so nobody says anything about it, and it goes with the others. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aBlockedFileHoldsNothingUp(boolean wasDownloaded) {
    var files = all.receive(2);
    all.download(files.get(0)).then().statusCode(200);
    if (wasDownloaded) {
      all.download(files.get(1)).then().statusCode(200);
    }
    all.findVirus(files.get(1));
    all.confirm(files).then().statusCode(204);
    assertConfirmed(files, 1);
    assertThat(all.one("SELECT body FROM core.email WHERE template = 'DELIVERY_RECEIPT'"))
        .contains(
            "Files confirmed now: 1.",
            "1 more file was blocked because of a virus. Nobody confirmed it, and it is deleted too.");
    assertThat(all.one("SELECT body FROM core.email WHERE template = 'DELIVERY_RECEIPT_COPY'"))
        .contains("Files confirmed now: 1.", "1 more file was blocked because of a virus.");
    var entry = entryOf(CONFIRMED);
    assertThat(entry).containsEntry("files", 1).containsEntry("blocked", 1);
    all.remove();
    all.assertNoCopyIsLeft();
  }

  /** As the page gets it. */
  private Map<String, Object> entryOf(String event) {
    return all.page().<Map<String, Object>>getList("history").stream()
        .filter(one -> event.equals(one.get("event")))
        .findFirst()
        .orElseThrow();
  }

  /** Somebody says "yes" about what the page showed. A virus that was found since isn't in that. */
  @Test
  void aVirusThatThePageDidNotShowIsShownFirst() {
    var files = all.downloaded(2);
    var old = all.press(all.admin(), files);
    all.findVirus(files.get(1));
    assertRefused(all.confirm(old), 409, "files-changed");
    assertNothingHappened(files);
    assertThat(all.page().getList("rounds[0].files.blocked", Boolean.class))
        .containsExactlyInAnyOrder(false, true);
    // And one that says more than is so.
    var wrong = all.press(all.admin(), files);
    wrong.put("blocked", files);
    assertRefused(all.confirm(wrong), 409, "files-changed");
    assertNothingHappened(files);
    all.confirm(files).then().statusCode(204);
    assertConfirmed(files, 1);
  }

  @Test
  void withOnlyBlockedFilesThereIsNothingToConfirm() {
    var files = all.downloaded(2);
    files.forEach(all::findVirus);
    assertRefused(all.confirm(files), 409, "files-changed");
    assertNothingHappened(files);
  }

  // Who

  @Test
  void anotherPracticeHearsTheSameAsForWhatDoesNotExist() {
    var files = all.downloaded(1);
    var theirs = practices.person(all.stranger(), "PRACTICE_ADMIN");
    var session = practices.sessionOf(theirs);
    var body = all.press(theirs, files);
    var answers =
        List.of(
            postIn(
                session, all.path(all.practice(), all.opened().request(), "right-patient"), body),
            postIn(
                session, all.path(all.stranger(), all.opened().request(), "right-patient"), body),
            postIn(
                session,
                all.path(all.stranger(), UUID.randomUUID().toString(), "right-patient"),
                body));
    for (var answer : answers) {
      assertRefused(answer, 404, "not-found");
      assertThat(answer.asString()).isEqualTo(answers.getLast().asString());
    }
    assertNothingHappened(files);
  }

  /** In an own Request, a file of another practice is the same as one that doesn't exist. */
  @Test
  void theFilesOfAnotherPracticeCanNotBeNamed() {
    var files = all.downloaded(1);
    var press = all.press(all.admin(), files);
    for (var file : List.of(all.stranger().upload(), UUID.randomUUID())) {
      press.put("files", List.of(files.getFirst(), file));
      press.put("blocked", List.of(file));
      assertRefused(all.confirm(press), 409, "files-changed");
    }
    assertNothingHappened(files);
  }

  @Test
  void theSuperAdminConfirmsNothingAlsoWhileHelping() {
    var files = all.downloaded(1);
    var superAdmin = helper.signedIn(helper.account());
    var body = all.press(all.admin(), files);
    body.put("pressedBy", SignInHelper.EMAIL);
    var url = all.path(all.practice(), all.opened().request(), "right-patient");
    assertRefused(postIn(superAdmin, url, body), 404, "not-found");
    var entry = SignInHelper.startHelping(superAdmin, all.practice().id());
    assertRefused(SignInHelper.callHelping(superAdmin, entry, "POST", url, body), 404, "not-found");
    assertNothingHappened(files);
  }

  @Test
  void anOldPageOfSomebodyElseConfirmsNothing() {
    var files = all.downloaded(1);
    var staff = practices.person(all.practice(), "STAFF");
    assertRefused(all.confirm(all.press(staff, files)), 404, "not-found");
    assertNothingHappened(files);
  }

  @Test
  void aSuspendedPracticeConfirmsNothing() {
    var files = all.downloaded(1);
    all.suspend();
    assertRefused(all.confirm(files), 403, "practice-suspended");
    assertNothingHappened(files);
    all.endSuspension();
    all.confirm(files).then().statusCode(204);
  }

  // TWICE, LOST_ANSWER

  @Test
  void theSamePressAgainSaysDone() {
    var files = all.downloaded(2);
    var press = all.press(all.admin(), files);
    for (var time = 0; time < 3; time++) {
      all.confirm(press).then().statusCode(204);
      clock.forward(Duration.ofMinutes(1));
    }
    assertConfirmed(files, 2);
    all.remove();
    // The files are forgotten by then, and what was confirmed isn't.
    all.signInAgain();
    all.confirm(press).then().statusCode(204);
    assertThat(all.count(RECEIPTS)).isEqualTo("1");
    // A page that showed something else hears that it is old.
    press.put("newest", UUID.randomUUID().toString());
    assertRefused(all.confirm(press), 409, "request-changed");
  }

  @Test
  void twoPeopleAtOnceConfirmItOnce() throws Exception {
    var files = all.downloaded(2);
    var staff = practices.person(all.practice(), "STAFF");
    var theirs = practices.sessionOf(staff);
    var mine = all.press(all.admin(), files);
    var press = all.press(staff, files);
    var url = all.path(all.practice(), all.opened().request(), "right-patient");
    for (var answer :
        helper.whileLocked(
            lockOfRequest(), () -> all.confirm(mine), () -> postIn(theirs, url, press))) {
      answer.get().then().statusCode(204);
    }
    assertConfirmed(files, 2);
    assertThat(all.outside()).hasSize(1);
  }

  private String lockOfRequest() {
    return "SELECT id FROM transfers.request WHERE id = '%s' FOR UPDATE"
        .formatted(all.opened().request());
  }

  private String lockOfPractice() {
    return "SELECT id FROM core.practice WHERE id = '%s' FOR UPDATE".formatted(all.practice().id());
  }

  // CRASH and faults

  /** Each thing that it writes down. A fault in any of them undoes all of it. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "core.stored_file | INSERT | NEW.purpose = 'RECEIPT'",
        "core.stored_file | UPDATE | NEW.purpose = 'RECEIPT'",
        "core.incoming_file | UPDATE | NEW.state = 'REMOVING'",
        "core.outside_entry | INSERT | true",
        "core.history | INSERT | NEW.type = 'RECEIVED_FILES_CONFIRMED'",
        "core.history | INSERT | NEW.type = 'REQUEST_STATUS_CHANGED'",
        "transfers.request | UPDATE | NEW.status = 'COMPLETE'",
        "transfers.receipt | INSERT | true",
        "core.email | INSERT | NEW.template = 'DELIVERY_RECEIPT'",
        "core.email | INSERT | NEW.template = 'DELIVERY_RECEIPT_COPY'"
      })
  void aFaultUndoesAllOfIt(String table, String change, String when) {
    var files = all.downloaded(3);
    all.fail(table, change, when);
    assertThat(all.confirm(files).statusCode()).isGreaterThanOrEqualTo(500);
    assertNothingHappened(files);
    assertThat(all.status()).isEqualTo("RECEIVED");
    all.failNoMore();
    all.confirm(files).then().statusCode(204);
    assertConfirmed(files, 3);
  }

  /** The last of the files fails, after the others were given up. */
  @Test
  void aFaultAtTheLastFileKeepsAllOfThem() {
    var files = all.downloaded(3);
    all.fail(
        "core.incoming_file",
        "UPDATE",
        "NEW.state = 'REMOVING' AND NEW.id = '%s'"
            .formatted(files.stream().max(String::compareTo).orElseThrow()));
    assertThat(all.confirm(files).statusCode()).isGreaterThanOrEqualTo(500);
    assertNothingHappened(files);
  }

  /** RECEIPT_STORE_DOWN, and a stop right after it was stored. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void withoutAStoredReceiptNothingIsConfirmed(boolean isStored) {
    var files = all.downloaded(2);
    var vault =
        new FileVault(transactions, evidence, outbox, gate, clock) {
          @Override
          public void store(NewFile file) {
            if (isStored) {
              super.store(file);
            }
            throw new Crash();
          }
        };
    assertThatThrownBy(() -> confirmWith(with(vault), files)).isInstanceOf(Crash.class);
    assertNothingHappened(files);
    assertThat(all.status()).isEqualTo("RECEIVED");
    all.confirm(files).then().statusCode(204);
    assertConfirmed(files, 2);
  }

  /** The page has given up by then, and doesn't know what happened. */
  @Test
  void afterTheTimeOfThePageNothingIsConfirmed() {
    var files = all.downloaded(1);
    var vault =
        new FileVault(transactions, evidence, outbox, gate, clock) {
          @Override
          public void store(NewFile file) {
            super.store(file);
            clock.forward(Duration.ofSeconds(25));
          }
        };
    assertThatThrownBy(() -> confirmWith(with(vault), files)).hasMessageContaining("took too long");
    assertNothingHappened(files);
  }

  /** A stop while one file is deleted after the other. Whatever was given up goes all the same. */
  @ParameterizedTest
  @ValueSource(ints = {1, 2, 3})
  void afterAStopEveryCopyGoesAllTheSame(int number) {
    var files = all.downloaded(3);
    all.confirm(files).then().statusCode(204);
    records.beforeRemoval(
        number,
        () -> {
          throw new Crash();
        });
    assertThatThrownBy(removals::runDue).isInstanceOf(Crash.class);
    clock.forward(Duration.ofHours(1));
    all.remove();
    all.assertNoCopyIsLeft();
    assertThat(all.count(RECEIPTS)).isEqualTo("1");
  }

  // What changes between the two questions

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "403 | practice-suspended | UPDATE core.practice SET status = 'SUSPENDED'",
        "409 | request-changed | UPDATE transfers.request SET status = 'SENT', sent_mark = gen_random_uuid() WHERE status = 'RECEIVED'",
        "409 | files-not-downloaded | UPDATE core.incoming_file SET first_downloaded_at = NULL",
        "409 | files-changed | UPDATE core.incoming_file SET virus_found_at = now()",
        "409 | files-changed | UPDATE core.incoming_file SET state = 'REMOVING', name = NULL, removing_since = now(), next_try = now() WHERE id = (SELECT min(id::text)::uuid FROM core.incoming_file)",
      })
  void everythingIsAskedAgain(int status, String code, String change) {
    var files = all.downloaded(2);
    all.whileTheReceiptIsWritten(change);
    assertRefused(all.confirm(files), status, code);
    assertThat(all.history(CONFIRMED)).isEmpty();
    assertThat(all.outside()).isEmpty();
    assertThat(all.count(RECEIPTS)).isEqualTo("0");
    assertThat(all.count("core.incoming_file WHERE state = 'PASSED'"))
        .isEqualTo(change.contains("REMOVING") ? "1" : "2");
  }

  /** The same for one of them, which the page didn't show as blocked. */
  @Test
  void aVirusThatIsFoundMeanwhileStopsIt() {
    var files = all.downloaded(2);
    all.whileTheReceiptIsWritten(
        "UPDATE core.incoming_file SET virus_found_at = now() WHERE id = '%s'"
            .formatted(files.get(1)));
    assertRefused(all.confirm(files), 409, "files-changed");
    assertNothingHappened(files);
  }

  /** The same, and the last transaction already waits for that file. */
  @Test
  void aVirusThatIsWrittenFirstStopsIt() throws Exception {
    var files = all.downloaded(2);
    var press = all.press(all.admin(), files);
    var answer =
        helper.whileItChanges(
            "UPDATE core.incoming_file SET virus_found_at = '%s' WHERE id = '%s'"
                .formatted(clock.instant(), files.get(1)),
            () -> all.confirm(press));
    assertRefused(answer, 409, "files-changed");
    assertNothingHappened(files);
  }

  /** The receipt would say a wrong moment, so it is written again, and the first one goes. */
  @Test
  void whatChangesInTheReceiptMeanwhileIsWrittenAgain() {
    var files = all.downloaded(2);
    all.whileTheReceiptIsWritten("UPDATE core.practice SET time_zone = 'Australia/Perth'");
    all.confirm(files).then().statusCode(204);
    assertConfirmed(files, 2);
    assertThat(
            helper.asAdministrator(
                """
                SELECT s.state FROM core.stored_file s
                WHERE s.purpose = 'RECEIPT' AND s.id NOT IN (SELECT file_id FROM transfers.receipt)\
                """))
        .hasSize(1);
  }

  // At the same moment

  @Test
  void aDownloadThatCameFirstIsFinishedFirst() throws Exception {
    var files = all.downloaded(1);
    var press = all.press(all.admin(), files);
    var answers =
        helper.whileLocked(
            lockOfRequest(), () -> all.download(files.getFirst()), () -> all.confirm(press));
    answers.get(0).get().then().statusCode(200);
    answers.get(1).get().then().statusCode(204);
    assertConfirmed(files, 1);
  }

  @Test
  void aDownloadAfterTheConfirmationGetsNothing() throws Exception {
    var files = all.downloaded(1);
    var press = all.press(all.admin(), files);
    all.stopAtTheEnd();
    var answers =
        helper.whileLocked(
            ReceivedFiles.END_OF_ALL,
            () -> all.confirm(press),
            () -> all.download(files.getFirst()));
    answers.get(0).get().then().statusCode(204);
    assertRefused(answers.get(1).get(), 404, "not-found");
    assertThat(all.history("FILE_DOWNLOADED")).hasSize(1);
  }

  /** Whoever is first. The other one finds no file any more, and says nothing wrong. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theEndOfTheTimeAndAConfirmation(boolean isConfirmedFirst) throws Exception {
    var files = all.downloaded(2);
    emails.sendDue();
    var over = all.endOf(files.getFirst());
    assertThat(all.workAt(over.minus(Duration.ofDays(1)))).hasSize(1);
    clock.stopAt(over);
    all.signInAgain();
    var press = all.press(all.admin(), files);
    Callable<Integer> confirm = () -> all.confirm(press).statusCode();
    Callable<Integer> end =
        () -> {
          unconfirmed.run(
              PracticeScope.of(all.practice().id()), clock.instant().plus(Duration.ofMinutes(1)));
          return 0;
        };
    if (isConfirmedFirst) {
      all.stopAtTheEnd();
    }
    var answers =
        isConfirmedFirst
            ? helper.whileLocked(ReceivedFiles.END_OF_ALL, confirm, end)
            : helper.whileLocked(lockOfPractice(), end, confirm);
    var confirmed = answers.get(isConfirmedFirst ? 0 : 1).get();
    answers.get(isConfirmedFirst ? 1 : 0).get();
    assertThat(confirmed).isEqualTo(isConfirmedFirst ? 204 : 409);
    assertThat(all.status()).isEqualTo(isConfirmedFirst ? "COMPLETE" : "NOT_COLLECTED");
    assertThat(all.history(CONFIRMED)).hasSize(isConfirmedFirst ? 1 : 0);
    assertThat(all.history("UNCONFIRMED_FILES_DELETED")).hasSize(isConfirmedFirst ? 0 : 1);
    assertThat(all.outside()).hasSize(1);
    assertThat(files).allSatisfy(file -> assertThat(all.stateOf(file)).isEqualTo("REMOVING"));
  }

  @Test
  void aSuspensionThatCameFirstWins() throws Exception {
    var files = all.downloaded(1);
    var press = all.press(all.admin(), files);
    var answer =
        helper.whileItChanges(
            "UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '%s'"
                .formatted(all.practice().id()),
            () -> all.confirm(press));
    assertRefused(answer, 403, "practice-suspended");
    assertNothingHappened(files);
  }

  /** Once it is said to be deleted, a suspension doesn't keep it. */
  @Test
  void aSuspensionAfterwardsDoesNotStopTheDeletion() {
    var files = all.downloaded(2);
    all.confirm(files).then().statusCode(204);
    all.suspend();
    all.remove();
    all.assertNoCopyIsLeft();
  }

  // The deletion

  /** STORE_DOWN: for a day and longer, and then it works by itself. */
  @Test
  void aStoreThatIsDownIsTriedAgainAndTheSuperAdminHearsOfIt() {
    var files = all.downloaded(2);
    all.confirm(files).then().statusCode(204);
    records.goDown();
    for (var hour = 0; hour < 23; hour++) {
      removals.runDue();
      scans.runDue();
      clock.forward(Duration.ofHours(1));
    }
    assertThat(alerts()).isEmpty();
    for (var hour = 0; hour < 4; hour++) {
      removals.runDue();
      scans.runDue();
      clock.forward(Duration.ofHours(1));
    }
    assertThat(alerts())
        .singleElement()
        .asString()
        .contains("2 uploaded files", "should have been deleted")
        .doesNotContain("7KQ-4TX", CLINIC.name(), files.get(0), files.get(1));
    all.signInAgain();
    assertRefused(all.download(files.getFirst()), 404, "not-found");
    records.comeBack();
    all.remove();
    all.assertNoCopyIsLeft();
  }

  private List<String> alerts() {
    return helper.asAdministrator("SELECT body FROM core.email WHERE template = 'SCANS_LATE'");
  }

  /** One store that doesn't work never keeps what is in the other one. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void eachStoreIsAskedAlsoWhenTheOtherOneIsDown(boolean isRecordDown) {
    var files = all.downloaded(1);
    all.confirm(files).then().statusCode(204);
    if (isRecordDown) {
      records.goDown();
    } else {
      store.goDown();
    }
    removals.runDue();
    assertThat(store.countFiles()).isEqualTo(isRecordDown ? 0 : 1);
    assertThat(records.names()).hasSize(isRecordDown ? 1 : 0);
    // It isn't over before both did it.
    assertThat(all.stateOf(files.getFirst())).isEqualTo("REMOVING");
    records.comeBack();
    store.comeBack();
    clock.forward(Duration.ofHours(1));
    all.remove();
    all.assertNoCopyIsLeft();
  }

  /** Somebody may have opened it before it was confirmed, and have a copy. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aVirusInAFileThatIsBeingDeletedIsToldTheSuperAdmin(boolean isOfThePractice) {
    var file =
        isOfThePractice
            ? all.downloaded(1).getFirst()
            : sender.upload(all.opened(), "0 " + ReceivedFiles.NAME);
    if (isOfThePractice) {
      all.confirm(List.of(file)).then().statusCode(204);
    } else {
      helper.asAdministrator(
          "UPDATE core.incoming_file SET state = 'REMOVING', removing_since = now(), next_try = now() WHERE id = '%s'"
              .formatted(file));
    }
    sender.say(file, "THREATS_FOUND");
    scans.runDue();
    assertThat(all.stateOf(file)).isEqualTo("REMOVING");
    assertThat(all.of(file, "virus_found_at IS NOT NULL")).isEqualTo(isOfThePractice ? "t" : "f");
    assertThat(alerts()).hasSize(isOfThePractice ? 1 : 0);
    assertThat(alerts())
        .allSatisfy(body -> assertThat(body).contains("1 file has a virus that it passed before"));
  }

  /** In the first hour the original is still there. A copy that is missing isn't made again. */
  @Test
  void withinTheFirstHourBothCopiesGo() {
    var files = all.downloaded(2);
    records.lose(UUID.fromString(all.of(files.getFirst(), "stored_name")));
    var copied = records.copied().size();
    assertThat(store.countFiles()).isEqualTo(2);
    clock.forward(Duration.ofMinutes(30));
    all.confirm(files).then().statusCode(204);
    all.remove();
    clock.forward(Duration.ofDays(2));
    removals.runDue();
    scans.runDue();
    all.assertNoCopyIsLeft();
    assertThat(records.copied()).hasSize(copied);
    assertThat(alerts()).isEmpty();
  }

  /** The job found that the copy is missing, and at that moment somebody confirms. */
  @Test
  void aCopyThatIsMadeAgainMeanwhileGoesToo() {
    var files = all.downloaded(1);
    records.lose(UUID.fromString(all.of(files.getFirst(), "stored_name")));
    clock.forward(Duration.ofHours(1));
    records.beforeCopy(
        records.copied().size() + 1, () -> all.confirm(files).then().statusCode(204));
    removals.runDue();
    assertThat(all.status()).isEqualTo("COMPLETE");
    clock.forward(Duration.ofHours(1));
    all.remove();
    all.assertNoCopyIsLeft();
  }

  /** The same a moment earlier: the job has chosen it, and asks whether the copy is there. */
  @Test
  void aConfirmedFileIsNotCopiedAgain() {
    var files = all.downloaded(1);
    records.lose(UUID.fromString(all.of(files.getFirst(), "stored_name")));
    var copied = records.copied().size();
    clock.forward(Duration.ofHours(1));
    records.beforeFind(() -> all.confirm(files).then().statusCode(204));
    removals.runDue();
    assertThat(all.status()).isEqualTo("COMPLETE");
    assertThat(records.copied()).hasSize(copied);
    assertThat(all.count("core.file_alert")).isEqualTo("0");
    clock.forward(Duration.ofHours(1));
    all.remove();
    scans.runDue();
    all.assertNoCopyIsLeft();
    assertThat(alerts()).isEmpty();
  }

  /** As the page knows it, which says then that nothing happened. */
  @Test
  void whileTheStoreOfReceiptsIsDownThePageHearsThatNothingHappened() {
    var files = all.downloaded(1);
    QuarkusMock.installMockForType(new DownStore(evidence), FileStore.class);
    assertRefused(all.confirm(files), 503, "temporarily-unavailable");
    assertNothingHappened(files);
    assertThat(all.status()).isEqualTo("RECEIVED");
  }

  private record DownStore(FileStore real) implements FileStore {
    @Override
    public void add(Place place, UUID name, byte[] content) {
      throw new TemporarilyUnavailableException("The invented store is down");
    }

    @Override
    public Optional<byte[]> read(Place place, UUID name, int most) {
      return real.read(place, name, most);
    }

    @Override
    public void lock(Place place, UUID name) {
      real.lock(place, name);
    }

    @Override
    public void remove(Place place, UUID name) {
      real.remove(place, name);
    }
  }

  /** The receipt, the files and the History say the same, also when storing it takes a while. */
  @Test
  void allOfItHappensAtOneMoment() {
    var files = all.downloaded(1);
    clock.stopAt(Instant.parse("2026-12-24T03:04:58Z"));
    var vault =
        new FileVault(transactions, evidence, outbox, gate, clock) {
          @Override
          public void store(NewFile file) {
            super.store(file);
            clock.forward(Duration.ofSeconds(10));
          }
        };
    confirmWith(with(vault), files);
    assertThat(
            helper.asAdministrator(
                """
                SELECT to_char(at AT TIME ZONE 'UTC', 'HH24:MI:SS') FROM (
                  SELECT removing_since AS at FROM core.incoming_file
                  UNION ALL SELECT made_at FROM transfers.receipt WHERE kind = 'DELIVERY'
                  UNION ALL SELECT happened_at FROM core.history WHERE type = '%s') t\
                """
                    .formatted(CONFIRMED)))
        .containsExactly("03:04:58", "03:04:58", "03:04:58");
    assertThat(all.one("SELECT body FROM core.email WHERE template = 'DELIVERY_RECEIPT'"))
        .contains("Confirmed on 24 December 2026, 2:04 pm");
  }

  // What holds what

  /** In the order of all locks: whoever waits for one holds nothing that comes later. */
  @ParameterizedTest
  @ValueSource(strings = {"CONFIRM", "WARN", "END"})
  void everyLockIsTakenInItsOrder(String what) throws Exception {
    var files = all.downloaded(1);
    emails.sendDue();
    var end = all.endOf(files.getFirst());
    if (what.equals("WARN")) {
      clock.stopAt(end.minus(Duration.ofDays(3)));
    } else if (what.equals("END")) {
      all.withoutInbox();
      clock.stopAt(end);
    }
    var press = all.press(all.admin(), files);
    Callable<Integer> work =
        () -> {
          if (what.equals("CONFIRM")) {
            return all.confirm(press).statusCode();
          }
          unconfirmed.run(
              PracticeScope.of(all.practice().id()), clock.instant().plus(Duration.ofMinutes(1)));
          return 204;
        };
    var locks =
        List.of(
            """
            SELECT p.id FROM transfers.signing_pack p JOIN transfers.request r ON r.pack_id = p.id
            WHERE r.id = '%s' FOR UPDATE OF p\
            """
                .formatted(all.opened().request()),
            lockOfRequest(),
            "SELECT id FROM transfers.delivery WHERE id = '%s' FOR UPDATE"
                .formatted(all.deliveryOf(files.getFirst())),
            "SELECT id FROM core.incoming_file WHERE id = '%s' FOR UPDATE"
                .formatted(files.getFirst()));
    for (var place = 0; place < locks.size(); place++) {
      var later = locks.subList(place + 1, locks.size());
      // Only what the next one needs is asked here: after the first, nothing is left to do.
      all.fail("transfers.request", "UPDATE", "NEW.status IN ('COMPLETE', 'NOT_COLLECTED')");
      if (what.equals("WARN")) {
        all.failNoMore();
        all.fail("core.email", "INSERT", "NEW.template = 'FILES_DELETED_SOON'");
      }
      helper.whileOneWaits(
          locks.get(place),
          work,
          () -> {
            for (var lock : later) {
              assertThat(helper.asAdministrator(lock + " SKIP LOCKED")).as(lock).hasSize(1);
            }
          });
      all.failNoMore();
    }
  }

  // The receipts and their emails

  @Test
  void bothPracticesGetOneReceiptEach() {
    var files = all.downloaded(2);
    emails.sendDue();
    SentEmails.clear();
    clock.forward(Duration.ofMinutes(5));
    all.confirm(files).then().statusCode(204);
    emails.sendDue();
    emails.sendDue();
    // Each practice has one, and the Patient hears that it arrived.
    assertThat(SentEmails.all()).hasSize(3);
    assertThat(people.left())
        .singleElement()
        .satisfies(email -> assertThat(email.to()).isEqualTo(OpenedRequests.EMAIL));
    assertThat(SentEmails.all())
        .filteredOn(email -> email.to().equals(all.address()))
        .singleElement()
        .satisfies(email -> {
          assertThat(email.subject()).isEqualTo("Receipt for 7KQ-4TX: files confirmed");
          assertThat(email.text())
              .contains(
                  " has confirmed that the files for the request 7KQ-4TX belong to the right"
                      + " patient. Files confirmed now: 2. Confirmed on 24 December 2026, 12:",
                  "FilesAcross is deleting its copies now. Keep this email as your receipt.")
              .doesNotContain("http");
          assertThat(email.toString() + email.text()).doesNotContain(all.admin().email());
        });
    assertThat(SentEmails.all())
        .filteredOn(email -> email.to().equals(INBOX))
        .singleElement()
        .satisfies(email -> {
          assertThat(email.subject()).isEqualTo("Receipt for 7KQ-4TX: files confirmed");
          assertThat(email.text())
              .contains(
                  "You confirmed that the files for the request 7KQ-4TX belong to the right"
                      + " patient. Files confirmed now: 2. Confirmed on 24 December 2026, 12:",
                  "The signed form, the receipts and the history stay in FilesAcross.")
              .doesNotContain("http", CLINIC.name());
        });
    var stored =
        new String(
            StoredFiles.read(
                all.one(
                    """
                    SELECT s.stored_name FROM core.stored_file s
                    JOIN transfers.receipt r ON r.file_id = s.id WHERE r.kind = 'DELIVERY'\
                    """)),
            StandardCharsets.UTF_8);
    assertThat(stored)
        .startsWith("Receipt for 7KQ-4TX: files confirmed\n\n")
        .contains(
            " has confirmed that the files for the request 7KQ-4TX ", "Files confirmed now: 2.")
        .doesNotContain(OpenedRequests.PATIENT, ReceivedFiles.NAME, "Rita", "You confirmed");
    assertThat(
            all.one(
                """
                SELECT encode(s.hash, 'hex') FROM core.stored_file s
                JOIN transfers.receipt r ON r.file_id = s.id WHERE r.kind = 'DELIVERY'\
                """))
        .isEqualTo(HexFormat.of().formatHex(sha256(stored.getBytes(StandardCharsets.UTF_8))));
  }

  /** The provider says it twice. */
  @ParameterizedTest
  @CsvSource({
    "DELIVERY_RECEIPT, RETURNED, DELIVERY",
    "DELIVERY_RECEIPT_COPY, NO_MAILBOX, DELIVERY_COPY",
    "DELIVERY_RECEIPT, COMPLAINT, "
  })
  void aReceiptThatComesBackIsSaidOnce(String template, EmailReports.Kind kind, String receipt) {
    all.confirm(all.downloaded(1)).then().statusCode(204);
    emails.sendDue();
    var id = all.one("SELECT message_id FROM core.email WHERE template = '%s'".formatted(template));
    for (var time = 0; time < 2; time++) {
      report(new EmailReports.Report(id, kind, "receipt"));
    }
    var page = all.page();
    var found =
        places(page.getList("history.event", String.class))
            .filter(
                at -> page.getString("history[" + at + "].event").equals("RECEIPT_NOT_DELIVERED"))
            .map(at -> page.getString("history[" + at + "].receipt"))
            .toList();
    assertThat(found).isEqualTo(receipt == null ? List.of() : List.of(receipt));
  }

  private static Stream<Integer> places(List<?> list) {
    return Stream.iterate(0, at -> at + 1).limit(list.size());
  }

  private void report(EmailReports.Report report) {
    var left = new ArrayList<>(List.of(report));
    var given =
        new EmailReports() {
          @Override
          public List<Report> next() {
            return List.copyOf(left);
          }

          @Override
          public void remove(Report read) {
            left.remove(read);
          }
        };
    new EmailWorker(transactions, outbox, sending, given, from, links, modules, gate, clock)
        .readReports();
    assertThat(left).isEmpty();
  }

  @Test
  void aWarningThatComesBackIsSaidOnce() {
    var files = all.receive(1);
    emails.sendDue();
    assertThat(all.workAt(all.endOf(files.getFirst()).minus(Duration.ofDays(1)))).hasSize(1);
    var id = all.one("SELECT message_id FROM core.email WHERE template = 'FILES_DELETED_SOON'");
    for (var kind : List.of(EmailReports.Kind.RETURNED, EmailReports.Kind.NO_MAILBOX)) {
      report(new EmailReports.Report(id, kind, "receipt"));
    }
    assertThat(all.history(NOT_WARNED)).containsExactly(NOT_WARNED + " JOB {}");
    // It had left once, so nothing waits for another one.
    all.workAt(all.endOf(files.getFirst()));
    assertThat(all.status()).isEqualTo("NOT_COLLECTED");
  }

  private static final String NOT_WARNED = "DELETION_WARNING_NOT_DELIVERED";

  private String warning(int place) {
    return helper
        .asAdministrator(
            "SELECT message_id FROM core.email WHERE template = 'FILES_DELETED_SOON' ORDER BY id")
        .get(place);
  }

  /** The first one has left, so it keeps its row, and somebody still hears of it. */
  @Test
  void anEarlierWarningCanStillComeBack() {
    var files = all.receive(1);
    emails.sendDue();
    var end = all.endOf(files.getFirst());
    assertThat(all.workAt(end.minus(Duration.ofDays(7)))).hasSize(1);
    assertThat(all.workAt(end.minus(Duration.ofDays(1)))).hasSize(1);
    report(new EmailReports.Report(warning(0), EmailReports.Kind.RETURNED, "receipt"));
    assertThat(all.history(NOT_WARNED)).hasSize(1);
  }

  /** What it said isn't so any more, so it makes no difference that it came back. */
  @ParameterizedTest
  @ValueSource(strings = {"CONFIRMED", "MOVED"})
  void aWarningThatIsOldByThenIsNotMissed(String what) {
    var files = all.downloaded(1);
    emails.sendDue();
    assertThat(all.workAt(all.endOf(files.getFirst()).minus(Duration.ofDays(7)))).hasSize(1);
    if (what.equals("CONFIRMED")) {
      all.signInAgain();
      all.confirm(files).then().statusCode(204);
    } else {
      all.suspend();
      clock.forward(Duration.ofDays(1));
      all.endSuspension();
    }
    report(new EmailReports.Report(warning(0), EmailReports.Kind.RETURNED, "receipt"));
    assertThat(all.history(NOT_WARNED)).isEmpty();
  }

  /** Between the confirmation and its email. Nobody else may get it. */
  @ParameterizedTest
  @ValueSource(strings = {"RETURNED", "COMPLAINT", "REPLACED"})
  void aReceiptThatCannotLeaveIsSaidAndChangesNothingElse(String problem) {
    all.confirm(all.downloaded(1)).then().statusCode(204);
    SentEmails.clear();
    if (problem.equals("REPLACED")) {
      practices.replaceAddress(all.practice(), CLINIC.entry(), "new@middle.example");
    } else {
      helper.asAdministrator(
          """
          SET LOCAL session_replication_role = replica;
          UPDATE transfers.directory_address SET problem = '%s' WHERE entry_id = '%s'\
          """
              .formatted(problem, CLINIC.entry()));
    }
    emails.sendDue();
    assertThat(SentEmails.all())
        .filteredOn(email -> email.subject().contains("files confirmed"))
        .extracting(EmailSender.Email::to)
        .containsExactly(INBOX);
    assertThat(all.history("RECEIPT_NOT_DELIVERED"))
        .contains("RECEIPT_NOT_DELIVERED JOB {\"CHOICE\": \"DELIVERY\"}");
    assertThat(all.status()).isEqualTo("COMPLETE");
    assertThat(all.count(RECEIPTS)).isEqualTo("1");
  }

  /** A warning that still waits would say that nobody has confirmed them. */
  @Test
  void aWarningThatWaitsIsNotSentAnyMore() {
    var files = all.downloaded(1);
    emails.sendDue();
    clock.stopAt(all.endOf(files.getFirst()).minus(Duration.ofDays(2)));
    all.work();
    assertThat(all.waiting("FILES_DELETED_SOON")).hasSize(1);
    all.signInAgain();
    all.confirm(files).then().statusCode(204);
    assertThat(all.waiting("FILES_DELETED_SOON")).isEmpty();
    SentEmails.clear();
    emails.sendDue();
    assertThat(ReceivedFiles.sent())
        .hasSize(2)
        .allSatisfy(email -> assertThat(email.subject()).startsWith("Receipt for "));
  }

  @Test
  void theOtherRequestsOfThePracticeStayAsTheyAre() {
    var theirs = all.receive(all.other(), 1);
    var files = all.downloaded(1);
    all.confirm(files).then().statusCode(204);
    all.remove();
    assertThat(all.status(all.other())).isEqualTo("RECEIVED");
    assertThat(all.stateOf(theirs.getFirst())).isEqualTo("PASSED");
    assertThat(records.names())
        .isEqualTo(Set.of(UUID.fromString(all.of(theirs.getFirst(), "stored_name"))));
  }

  /** The database refuses what no program of ours does. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "receipt_delivery_id_kind_key | INSERT INTO transfers.receipt (id, request_id, delivery_id, kind, file_id, made_at) SELECT gen_random_uuid(), r.request_id, r.delivery_id, 'DELIVERY', f.file_id, now() FROM transfers.receipt r, transfers.signed_form f WHERE r.kind = 'DELIVERY' LIMIT 1",
        "incoming_file_stays_given_up | UPDATE core.incoming_file SET state = 'PASSED' WHERE state = 'REMOVING'",
        "request_status_table | UPDATE transfers.request SET status = 'RECEIVED' WHERE status = 'COMPLETE'"
      })
  void whatWasConfirmedStaysConfirmed(String rule, String change) {
    all.confirm(all.downloaded(1)).then().statusCode(204);
    assertThatThrownBy(() ->
            transactions.run(
                PracticeScope.of(all.practice().id()),
                connection -> {
                  try (var statement = connection.createStatement()) {
                    return statement.executeUpdate(change);
                  }
                }))
        .rootCause()
        .isInstanceOfSatisfying(
            PSQLException.class,
            error -> assertThat(error.getServerErrorMessage().getConstraint()).isEqualTo(rule));
  }

  /** {@link com.filesacross.core.files.ReleasedFiles#remove} leaves that to the database. */
  @Test
  void theNameGoesAtTheMomentThatAFileIsGivenUp() {
    var file = all.receive(1).getFirst();
    assertThat(all.of(file, "name")).isNotBlank();
    helper.asAdministrator(
        "UPDATE core.incoming_file SET state = 'REMOVING', removing_since = now(), next_try = now() WHERE id = '%s'"
            .formatted(file));
    assertThat(all.of(file, "state, name IS NULL")).isEqualTo("REMOVING t");
  }

  /** Its page may still be open. It hears that they came, and not what became of them. */
  @Test
  void theOldPracticeStillHearsThatTheyCame() {
    var files = all.downloaded(2);
    var before = all.opened().post("/released", null);
    before.then().statusCode(200).body("released", equalTo(true));
    assertThat(before.jsonPath().getList("files", String.class))
        .containsExactlyInAnyOrderElementsOf(files);
    all.confirm(files).then().statusCode(204);
    for (var isGone : new boolean[] {false, true}) {
      if (isGone) {
        removals.runDue();
      }
      var after = all.opened().post("/released", null);
      after.then().statusCode(200).body("released", equalTo(true)).body("files", hasSize(0));
      for (var same : List.of("at", "address", "leftOut")) {
        assertThat(after.jsonPath().<Object>get(same))
            .as(same)
            .isEqualTo(before.jsonPath().get(same));
      }
      assertThat(after.jsonPath().getMap("").keySet())
          .isEqualTo(before.jsonPath().getMap("").keySet());
    }
  }

  /** What is over stays over: it can only be asked for again (Story 4.9). */
  @Test
  void aConfirmedRequestHasNoWayBack() {
    all.confirm(all.downloaded(1)).then().statusCode(204);
    var possible = new ArrayList<String>();
    for (var to : Status.values()) {
      for (var reason : ClosedReason.values()) {
        if (StatusTable.allows(Status.COMPLETE, to, reason)) {
          possible.add(to + " " + reason);
        }
      }
      if (StatusTable.allows(Status.COMPLETE, to, null)) {
        possible.add(to.name());
      } else if (to != Status.CLOSED) {
        assertThatThrownBy(() ->
                transactions.run(
                    PracticeScope.of(all.practice().id()),
                    connection -> {
                      lifecycle.change(
                          connection,
                          Actor.person(all.admin().id()),
                          UUID.fromString(all.opened().request()),
                          to,
                          null);
                      return null;
                    }))
            .as("to %s", to)
            .isInstanceOf(StatusRefusedException.class);
      }
    }
    assertThat(possible).containsExactly("SENT");
    assertThat(all.status()).isEqualTo("COMPLETE");
  }
}
