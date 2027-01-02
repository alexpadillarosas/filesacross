package com.filesacross.server.visitor;

import static com.filesacross.server.testing.RandomParts.withoutIds;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.FilePurpose.Place;
import com.filesacross.core.files.FileStore;
import com.filesacross.server.files.LocalFileStore;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Asked;
import com.filesacross.server.testing.OpenedRequests.How;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.StoredFiles;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.pdf.SignedFormPrinter;
import com.filesacross.transfers.requests.FormCopy;
import io.quarkus.test.junit.QuarkusMock;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.apache.commons.logging.LogFactory;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What an Old Practice sees of a Request that it has open (Story 3.5). */
@ServerTest
class SentRequestTest {

  private static final Asked CLINIC =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000aa"),
          "Middle Street Clinic",
          "Dubbo",
          "0255501010",
          "7KQ-4TX");

  private static final String REQUEST = "/request";
  private static final String COPY = "/signed-form";
  private static final String SAVED = "SIGNED_FORM_COPY_SAVED VISITOR";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;

  private final FileStore folder = new LocalFileStore(StoredFiles.FOLDER, Clock.systemUTC());
  private final List<String> log = new ArrayList<>();
  private final Handler recorder =
      new Handler() {
        @Override
        public void publish(LogRecord line) {
          synchronized (log) {
            log.add(line.getLoggerName() + " " + line.getMessage() + " " + line.getThrown());
            if (line.getParameters() != null) {
              log.add(List.of(line.getParameters()).toString());
            }
          }
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
      };

  private Practice practice;
  private Opened opened;

  @BeforeEach
  void start() {
    helper.startEmpty();
    practice = practices.add().one();
    practices.nothingIsSigned();
    Logger.getLogger("").addHandler(recorder);
  }

  /** Whatever a test did, nothing about anybody may be in the log. */
  @AfterEach
  void nothingAboutAnybodyIsInTheLog() {
    Logger.getLogger("").removeHandler(recorder);
    clock.runNormally();
    assertThat(withoutIds(String.join("\n", log)))
        .doesNotContain("Zoë", "Zo", "zoe@", "1961", "0491", "Sam Signer", "sam@", "Middle Street")
        // The letter of the name that no font has.
        .doesNotContain("王");
  }

  private void open(How how) {
    opened = requests.open(practice, how, List.of(CLINIC)).getFirst();
    helper.asAdministrator("TRUNCATE core.history");
  }

  private Response see() {
    return opened.post(REQUEST, null);
  }

  private Response download() {
    return opened.post(COPY, null);
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
    assertNothingOfThePatient(answer);
  }

  private static void assertNothingOfThePatient(Response answer) {
    assertThat(answer.asString() + answer.headers())
        .doesNotContain("Zo", "1961", "0491", "Sam", "zoe", "sam@", "Invented Records");
  }

  private String storedName() {
    return helper.asAdministrator("SELECT stored_name FROM core.stored_file").getFirst();
  }

  // SEE

  @Test
  void itShowsThePatientWhoAsksAndTheForm() {
    open(How.DRAWN);
    var answer = see();
    answer
        .then()
        .statusCode(200)
        .header("Cache-Control", "no-store")
        .body("reference", equalTo("7KQ-4TX"))
        .body("urgent", equalTo(true))
        .body("practice.name", equalTo("Invented Practice One"))
        .body("practice.phone", equalTo("(02) 5550 1199"))
        .body("software", equalTo("Invented Records 7"))
        .body("patient.name", equalTo(OpenedRequests.PATIENT))
        .body("patient.previousName", equalTo(OpenedRequests.PREVIOUS_NAME))
        .body("patient.dateOfBirth", equalTo("1961-04-23"))
        .body("patient.phone", equalTo("0491 570 006"))
        .body("patient.email", equalTo(OpenedRequests.EMAIL))
        .body("helper", nullValue())
        .body("signer", nullValue())
        .body("formState", equalTo("READY"))
        .body("form.oldPractice", equalTo("Middle Street Clinic"))
        .body("form.printable", equalTo(true))
        .body(
            "form.lines.findAll { it.kind == 'HEADING' }.text",
            contains("The details", "Who will be asked", "What you should know", "Signature"))
        .body(
            "form.lines.find { it.kind == 'DRAWING' }.strokes",
            equalTo(List.of(List.of(100, 200, 400, 100, 700, 300), List.of(800, 50))));
    assertThat(saidIn(answer))
        .containsExactlyInAnyOrder(
            "reference",
            "urgent",
            "practice",
            "software",
            "patient",
            "formState",
            "form",
            "answers",
            "reminder",
            "usbRefused",
            "uploads");
    // Never what only the practice may know. The appointment is on 3 February.
    assertThat(answer.asString()).doesNotContain("2027-02-03", "3/2/2027", "February");
    // The other days are for a reminder.
    var others = new HashMap<String, Object>(answer.jsonPath().getMap(""));
    others.remove("reminder");
    assertThat(others.toString()).doesNotContain("2027");
    var days = new HashMap<String, Object>();
    var today = LocalDate.ofInstant(clock.instant(), ZoneId.of("Australia/Sydney"));
    days.put("first", today.plusDays(1).toString());
    days.put("last", today.plusDays(30).toString());
    assertThat(answer.jsonPath().getMap("reminder")).isEqualTo(days);
    // Looking isn't recorded, only that the link was opened, which was before.
    assertThat(helper.history()).isEmpty();
  }

  /** Staff pause only what they would send by themselves. */
  @Test
  void duringAPauseEverythingWorks() {
    open(How.DRAWN);
    practices.pauseReminders(practice, opened.request());
    opened.cookies().clear();
    requests.enter(opened);
    see().then().statusCode(200).body("formState", equalTo("READY"));
    download().then().statusCode(200);
    opened
        .post(
            "/answer",
            Map.of("kind", "NEEDS_HELP", "press", "0197e000-0000-7000-8000-00000000beef"))
        .then()
        .statusCode(200);
  }

  @Test
  void aPracticeThatNamedNoProgramNamesNone() {
    open(How.TYPED);
    helper.asAdministrator("UPDATE core.practice SET software = NULL");
    see()
        .then()
        .statusCode(200)
        .body("software", nullValue())
        .body("form.lines.find { it.label == 'Typed name' }.text", equalTo(OpenedRequests.PATIENT));
  }

  @Test
  void aRememberedBrowserSeesTheSame() {
    open(How.DRAWN);
    var before = see().asString();
    opened.cookies().keySet().removeIf(name -> name.startsWith(SignInHelper.LINK_VISIT));
    assertRefused(see(), 401, "not-signed-in");
    comeBack();
    assertThat(see().asString()).isEqualTo(before);
    download().then().statusCode(200);
  }

  // SIGNED_FOR

  @ParameterizedTest
  @CsvSource({"PARENT, ", "OTHER, Executor & <friend>"})
  void itSaysWhoSignedForThePatient(How how, String words) throws IOException {
    open(how);
    see()
        .then()
        .statusCode(200)
        .body("signer.name", equalTo(OpenedRequests.SIGNER))
        .body("signer.authority", equalTo(how.name()))
        .body("signer.words", equalTo(words))
        .body("signer.phone", equalTo("0491 570 156"))
        .body("signer.email", equalTo(OpenedRequests.SIGNER_EMAIL))
        .body("helper", nullValue())
        .body("form.lines.find { it.label == 'Signed for' }.text", equalTo(OpenedRequests.PATIENT));
    assertThat(textOf(download()))
        .contains("Signed by " + OpenedRequests.SIGNER)
        .contains("Signed for " + OpenedRequests.PATIENT)
        .contains(words == null ? "Signs as Parent" : words)
        // What Staff saw of that person stays with them.
        .doesNotContain("licence");
  }

  @Test
  void itSaysWhoHelped() {
    open(How.HELPED);
    see()
        .then()
        .statusCode(200)
        .body("helper", equalTo(OpenedRequests.HELPER))
        .body("signer", nullValue());
  }

  // PDF and FILE_NAME

  @Test
  void thePdfHasOnlyTheReferenceInItsNameAndIsRecorded() throws IOException {
    open(How.DRAWN);
    var answer = download();
    answer
        .then()
        .statusCode(200)
        .contentType("application/pdf")
        .header("Cache-Control", "no-store")
        .header("Content-Disposition", "attachment; filename=\"signed-form-7KQ-4TX.pdf\"");
    assertThat(textOf(answer))
        .contains("Copy of the signed form for Middle Street Clinic")
        .contains("Reference 7KQ-4TX", OpenedRequests.PATIENT, "Drawn on the screen")
        .contains("Invented Practice One will ask Middle Street Clinic in Dubbo, NSW");
    assertThat(
            helper.asAdministrator(
                "SELECT concat_ws(' ', type, actor_kind, subject_id, details) FROM core.history"))
        .containsExactly(SAVED + " " + opened.request() + " {}");
    assertThat(download().asByteArray()).isEqualTo(answer.asByteArray());
    assertThat(helper.history()).containsExactly(SAVED, SAVED);
    assertThat(StoredFiles.names()).as("Nothing else is kept").hasSize(1);
  }

  private static String textOf(Response answer) throws IOException {
    answer.then().statusCode(200);
    try (var document = Loader.loadPDF(answer.asByteArray())) {
      return new PDFTextStripper().getText(document).replaceAll("\\s+", " ");
    }
  }

  @Test
  void afterAHundredInADayItSaysWhenTheNextOneIsPossible() {
    open(How.TYPED);
    helper.asAdministrator(
        """
        INSERT INTO core.history (id, type, happened_at, actor_kind, subject_id, details, practice_id)
        SELECT gen_random_uuid(), 'SIGNED_FORM_COPY_SAVED', '%s'::timestamptz + number * interval '1 second',
          'VISITOR', '%s', '{}', '%s' FROM generate_series(1, 99) number\
        """
            .formatted(clock.instant(), opened.request(), practice.id()));
    clock.forward(Duration.ofSeconds(100));
    var first = clock.instant().minusSeconds(99);
    download().then().statusCode(200);
    var limit = download();
    assertRefused(limit, 429, "copy-limit");
    limit.then().body("nextAt", equalTo(first.plus(Duration.ofDays(1)).toString()));
    assertThat(helper.history()).hasSize(100);
    see().then().statusCode(200);

    clock.forward(Duration.ofDays(1).minusSeconds(100));
    comeBack();
    assertRefused(download(), 429, "copy-limit");
    clock.forward(Duration.ofSeconds(1));
    download().then().statusCode(200);
    assertRefused(download(), 429, "copy-limit");
  }

  /** After its time, a browser that was remembered opens it again without a code. */
  private void comeBack() {
    var answer = opened.post("/resume", Map.of("reopen", true));
    answer.then().statusCode(200);
    opened.cookies().putAll(answer.getCookies());
  }

  // SCRIPTS

  @Test
  void itSaysWhenThePdfCannotShowEveryLetter() throws IOException {
    opened =
        requests
            .open(
                practice,
                How.TYPED,
                List.of(
                    new Asked(
                        CLINIC.entry(),
                        "王 Clinic",
                        CLINIC.suburb(),
                        CLINIC.phone(),
                        CLINIC.reference())))
            .getFirst();
    see()
        .then()
        .statusCode(200)
        .body("form.printable", equalTo(false))
        .body("form.oldPractice", equalTo("王 Clinic"));
    assertThat(textOf(download())).contains("Some letters in this copy can't be printed.");
  }

  // CHANGED_FORM

  @Test
  void aFormThatIsNotWhatWasSignedShowsNothingOfThePatient() {
    open(How.DRAWN);
    var name = storedName();
    var right = StoredFiles.read(name);
    StoredFiles.put(name, new String(right, UTF_8).replace("1961", "1962").getBytes(UTF_8));
    for (var time = 0; time < 2; time++) {
      assertChanged(see());
      assertRefused(download(), 409, "signed-form-changed");
    }
    assertThat(
            helper.asAdministrator(
                "SELECT concat_ws(' ', type, actor_kind, subject_id) FROM core.history"))
        .containsExactly("SIGNED_FORM_CHANGED VISITOR " + practice.signingPack());
    assertThat(helper.asAdministrator("SELECT template FROM core.email WHERE file_id IS NOT NULL"))
        .containsExactly("FILE_CHANGED");
    // Also while the store doesn't answer.
    clock.forward(Duration.ofMinutes(2));
    use(
        new Store(() -> {
          throw down();
        }));
    assertChanged(see());
    // For a moment, it isn't even asked again.
    assertRefused(download(), 409, "signed-form-changed");
    clock.forward(Duration.ofMinutes(2));
    assertRefused(download(), 503, "temporarily-unavailable");

    // Somebody puts the right one back.
    use(folder);
    StoredFiles.put(name, right);
    clock.forward(Duration.ofMinutes(2));
    see().then().statusCode(200).body("formState", equalTo("READY"));
  }

  private static void assertChanged(Response answer) {
    answer
        .then()
        .statusCode(200)
        .body("formState", equalTo("CHANGED"))
        .body("reference", equalTo("7KQ-4TX"))
        .body("practice.phone", equalTo("(02) 5550 1199"));
    assertNothingOfThePatient(answer);
    assertThat(saidIn(answer))
        .containsExactlyInAnyOrder(
            "reference",
            "urgent",
            "practice",
            "formState",
            "answers",
            "reminder",
            "usbRefused",
            "uploads");
    // Nobody sends a record on a form that nobody can read.
    answer.then().body("uploads", equalTo(false));
  }

  /** The names of everything that isn't left out. */
  private static List<String> saidIn(Response answer) {
    var said = answer.jsonPath().<String, Object>getMap("");
    return said.keySet().stream().filter(name -> said.get(name) != null).toList();
  }

  /** Its hash is right, so this would be a mistake of ours. */
  @Test
  void aFormThatNobodyCanReadShowsNothingEither() {
    open(How.DRAWN);
    var content = "An invented form of another kind";
    StoredFiles.put(storedName(), content.getBytes(UTF_8));
    helper.asAdministrator(
        "UPDATE core.stored_file SET hash = sha256('%s'), size = %s"
            .formatted(content, content.length()));
    assertNotReadable("No copy could be made of the signed form");
  }

  @Test
  void aRequestWithoutAFormShowsNothingEither() {
    open(How.DRAWN);
    helper.asAdministrator("DELETE FROM transfers.signed_form");
    assertNotReadable("A Request was sent without a signed form");
  }

  /** Staff hear it once for this Request, the log says it once, and nobody says that it changed. */
  private void assertNotReadable(String inTheLog) {
    for (var time = 0; time < 2; time++) {
      assertChanged(see());
      assertRefused(download(), 409, "signed-form-changed");
    }
    assertThat(
            helper.asAdministrator(
                "SELECT concat_ws(' ', type, actor_kind, subject_id) FROM core.history"))
        .containsExactly("SIGNED_FORM_NOT_READABLE VISITOR " + opened.request());
    assertThat(helper.asAdministrator("SELECT template FROM core.email WHERE file_id IS NOT NULL"))
        .isEmpty();
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM core.stored_file WHERE changed_at > '-infinity'"))
        .containsExactly("0");
    assertThat(log).filteredOn(line -> line.contains(inTheLog)).hasSize(1);
  }

  /** Then nothing shows that somebody could agree for the Patient. */
  @Test
  void whenNothingSaysWhoSignedNothingIsShownAndNothingDownloaded() {
    open(How.PARENT);
    helper.asAdministrator("DELETE FROM transfers.signer_check; DELETE FROM transfers.signer");
    assertChanged(see());
    assertRefused(download(), 409, "signed-form-changed");
    assertThat(helper.history()).isEmpty();
  }

  // The fonts and the queue for the PDFs

  /** Without fontconfig, Java has no fonts, and says that with an Error. */
  @Test
  void withoutFontsEverythingButThePdfIsThere() {
    open(How.DRAWN);
    QuarkusMock.installMockForType(
        new SignedFormPrinter() {
          @Override
          public boolean hasEveryLetter(FormCopy copy, String oldPractice) {
            throw new NoClassDefFoundError("Could not initialize an invented class");
          }

          @Override
          public byte[] print(FormCopy copy, String reference, String oldPractice) {
            throw new ExceptionInInitializerError("An invented error");
          }
        },
        SignedFormPrinter.class);
    see()
        .then()
        .statusCode(200)
        .body("formState", equalTo("READY"))
        .body("patient.name", equalTo(OpenedRequests.PATIENT))
        .body("form.lines.size()", greaterThan(10))
        .body("form.printable", equalTo(false));
    assertThat(log)
        .filteredOn(line -> line.contains("The PDF of a signed form can't be made"))
        .hasSize(1);
    assertRefused(download(), 503, "temporarily-unavailable");
    assertThat(log)
        .filteredOn(line -> line.contains("The PDF of a signed form can't be made"))
        .hasSize(2);
    assertThat(helper.history()).isEmpty();
  }

  /** So one link can't fill the queue for everybody: its second download doesn't wait at all. */
  @Test
  void oneLinkHasOnePdfOnItsWay() {
    open(How.DRAWN);
    var second = new ArrayList<Response>();
    var seconds = new ArrayList<Duration>();
    var store = new Store(() -> {});
    use(store);
    QuarkusMock.installMockForType(
        new SignedFormPrinter() {
          @Override
          public byte[] print(FormCopy copy, String reference, String oldPractice) {
            if (second.isEmpty()) {
              var start = System.nanoTime();
              second.add(download());
              seconds.add(Duration.ofNanos(System.nanoTime() - start));
            }
            return super.print(copy, reference, oldPractice);
          }
        },
        SignedFormPrinter.class);
    download().then().statusCode(200);
    assertRefused(second.getFirst(), 503, "temporarily-unavailable");
    assertThat(seconds.getFirst()).isLessThan(Duration.ofSeconds(3));
    assertThat(store.reads).isEqualTo(1);
    assertThat(helper.history()).containsExactly(SAVED);
  }

  @Test
  void twoLinksGetTheirPdfsOneAfterTheOther() throws Exception {
    var other =
        new Asked(
            UUID.fromString("0197e000-0000-7000-8000-0000000000ab"),
            "Hill Rooms",
            "Parkes",
            "0255502020",
            "CCC-CCD");
    var both = requests.open(practice, How.DRAWN, List.of(CLINIC, other));
    var inside = new AtomicInteger();
    var most = new AtomicInteger();
    var started = new CountDownLatch(1);
    QuarkusMock.installMockForType(
        new SignedFormPrinter() {
          @Override
          public byte[] print(FormCopy copy, String reference, String oldPractice) {
            most.accumulateAndGet(inside.incrementAndGet(), Math::max);
            started.countDown();
            try {
              // Time enough for the other one to come in, if it could.
              Thread.sleep(1000);
              return super.print(copy, reference, oldPractice);
            } catch (InterruptedException e) {
              throw new IllegalStateException(e);
            } finally {
              inside.decrementAndGet();
            }
          }
        },
        SignedFormPrinter.class);
    try (var threads = Executors.newFixedThreadPool(2)) {
      var first = threads.submit(() -> both.getFirst().post(COPY, null).statusCode());
      assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
      var second = threads.submit(() -> both.getLast().post(COPY, null).statusCode());
      assertThat(first.get(20, TimeUnit.SECONDS)).isEqualTo(200);
      assertThat(second.get(20, TimeUnit.SECONDS)).isEqualTo(200);
    }
    assertThat(most).hasValue(1);
  }

  /** Whatever a PDF can't show, its library would name in the log. */
  @Test
  void theLibraryOfThePdfWritesNothingToTheLog() {
    for (var name : List.of("org.apache.pdfbox.pdmodel.font.PDFont", "org.apache.fontbox.ttf")) {
      var library = LogFactory.getLog(name);
      assertThat(library.getClass().getName()).containsIgnoringCase("jboss");
      assertThat(library.isFatalEnabled()).isFalse();
      library.error("An invented line of the library");
    }
    assertThat(String.join("\n", log)).doesNotContain("An invented line of the library");
  }

  /** The invented rows of the other tests fit together, or those would see only a changed form. */
  @Test
  void theFormOfTwoPracticesIsReady() {
    helper.startEmpty();
    var one = practices.add().one();
    practices.checkCompletely(one, "0255501199");
    var cookie = practices.openLink(one).split("=", 2);
    var its = new Opened(CLINIC, "", "", one.link().toString(), Map.of(cookie[0], cookie[1]));
    its.post(REQUEST, null)
        .then()
        .statusCode(200)
        .body("formState", equalTo("READY"))
        .body("signer.authority", equalTo("PARENT"))
        .body(
            "form.lines.find { it.label == 'Signed by' }.text",
            equalTo("Invented Signer " + one.signingPack()))
        .body("signer.name", equalTo("Invented Signer " + one.signingPack()));
    assertThat(its.post(COPY, null).statusCode()).isEqualTo(200);
  }

  // STORE_DOWN

  @Test
  void whileTheStoreIsDownEverythingButTheFormIsThere() {
    open(How.PARENT);
    use(
        new Store(() -> {
          throw down();
        }));
    see()
        .then()
        .statusCode(200)
        .body("formState", equalTo("NOT_NOW"))
        .body("form", nullValue())
        .body("patient.name", equalTo(OpenedRequests.PATIENT))
        .body("signer.name", equalTo(OpenedRequests.SIGNER));
    assertRefused(download(), 503, "temporarily-unavailable");
    assertThat(helper.history()).isEmpty();
    assertThat(helper.asAdministrator("SELECT changed_at IS NULL FROM core.stored_file"))
        .containsExactly("t");
    use(folder);
    see().then().statusCode(200).body("formState", equalTo("READY"));
  }

  /** The store has few places for everybody. */
  @Test
  void oneLinkReadsOneFormAtATimeAndHoldsNothingMeanwhile() {
    open(How.DRAWN);
    var inside = new HashMap<String, Response>();
    use(
        new Store(() -> {
          if (inside.isEmpty()) {
            inside.put("begun", null);
            inside.put("see", see());
            inside.put("download", download());
            // The visitor does something else at the same moment, and doesn't wait.
            inside.put("stay", opened.post("/active", null));
          }
        }));
    see().then().statusCode(200).body("formState", equalTo("READY"));
    inside.get("see").then().statusCode(200).body("formState", equalTo("NOT_NOW"));
    assertRefused(inside.get("download"), 503, "temporarily-unavailable");
    inside.get("stay").then().statusCode(200);
    assertThat(helper.history()).isEmpty();
  }

  // ENDED_MEANWHILE

  /** Between the first question and the answer of the store. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE core.access_grant SET locked_at = made_at WHERE purpose = 'UPLOAD'",
        "UPDATE core.access_grant SET ended_at = made_at, end_reason = 'REPLACED' WHERE purpose = 'UPLOAD'",
        "UPDATE core.access_grant SET expires_at = made_at + interval '1 second' WHERE purpose = 'UPLOAD'",
        "UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'CLOSED_BY_STAFF'",
        TwoPractices.MARKED,
        "UPDATE core.practice SET status = 'SUSPENDED'",
        "DELETE FROM transfers.directory_address",
        "DELETE FROM core.link_visit",
        "UPDATE core.link_visit SET ends_at = started_at + interval '1 millisecond'"
      })
  void whateverEndsItWhileTheFormIsReadLeavesNothing(String what) {
    open(How.DRAWN);
    var ends =
        new Store(() -> {
          // The end of a link never moves, and a trigger refuses it, so it moves behind its back.
          helper.asAdministrator(
              what.contains("SET expires_at")
                  ? "SET session_replication_role = replica; %s; SET session_replication_role = DEFAULT"
                      .formatted(what)
                  : what);
          clock.forward(Duration.ofSeconds(1));
        });
    for (var isChanged : List.of(false, true)) {
      for (Supplier<Response> call : List.<Supplier<Response>>of(this::see, this::download)) {
        if (isChanged) {
          changeForm();
        }
        use(ends);
        assertRefused(call.get(), 401, "not-signed-in");
        assertThat(ends.reads).isEqualTo(1);
        assertNothingIsNoted();
        // And the next one doesn't even ask the store.
        assertRefused(call.get(), 401, "not-signed-in");
        assertThat(ends.reads).isEqualTo(1);
        use(folder);
        startAgain();
        ends.reads = 0;
      }
    }
  }

  private void changeForm() {
    var name = storedName();
    var right = new String(StoredFiles.read(name), UTF_8);
    StoredFiles.put(name, right.replace("1961", "1962").getBytes(UTF_8));
  }

  /** Also not that the form changed, which whoever may still see it would hear. */
  private void assertNothingIsNoted() {
    assertThat(helper.history()).isEmpty();
    assertThat(helper.asAdministrator("SELECT template FROM core.email WHERE file_id IS NOT NULL"))
        .isEmpty();
    assertThat(helper.asAdministrator("SELECT changed_at IS NULL FROM core.stored_file"))
        .containsExactly("t");
  }

  private void startAgain() {
    helper.startEmpty();
    practice = practices.add().one();
    practices.nothingIsSigned();
    open(How.DRAWN);
  }

  /** Nor is a form that changed then recorded for somebody who may see nothing any more. */
  @ParameterizedTest
  @CsvSource({"true, false", "true, true", "false, false", "false, true"})
  void aSuspensionBesideTheLastStepLeavesNothing(boolean isDownload, boolean isChanged)
      throws Exception {
    open(How.DRAWN);
    if (isChanged) {
      changeForm();
    }
    var answer =
        helper.whileItChanges(
            "UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '%s'"
                .formatted(practice.id()),
            isDownload ? this::download : this::see);
    assertRefused(answer, 401, "not-signed-in");
    assertNothingIsNoted();
  }

  private static void use(FileStore store) {
    QuarkusMock.installMockForType(store, FileStore.class);
  }

  private static TemporarilyUnavailableException down() {
    return new TemporarilyUnavailableException("The invented store is down");
  }

  /** Does something else before it reads. */
  private final class Store implements FileStore {

    private final Runnable before;
    private int reads;

    private Store(Runnable before) {
      this.before = before;
    }

    @Override
    public Optional<byte[]> read(Place place, UUID name, int most) {
      reads++;
      before.run();
      return folder.read(place, name, most);
    }

    @Override
    public void add(Place place, UUID name, byte[] content) {
      folder.add(place, name, content);
    }

    @Override
    public void lock(Place place, UUID name) {
      folder.lock(place, name);
    }

    @Override
    public void remove(Place place, UUID name) {
      folder.remove(place, name);
    }
  }
}
