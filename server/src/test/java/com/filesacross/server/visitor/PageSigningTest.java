package com.filesacross.server.visitor;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.files.FilePurpose.Place;
import com.filesacross.core.files.FileStore;
import com.filesacross.core.files.FileVault;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.History;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.core.pages.PageCodes;
import com.filesacross.core.pages.PageSearches;
import com.filesacross.core.pages.PublicBodies;
import com.filesacross.core.pages.PublicPages;
import com.filesacross.server.files.LocalFileStore;
import com.filesacross.server.testing.PageVisitor;
import com.filesacross.server.testing.RecordedStatements;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.StoredFiles;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.visitor.FormResource.SignFormRequest;
import com.filesacross.server.visitor.PublicFormResource.PublicFormRequest;
import com.filesacross.transfers.requests.FormWords;
import com.filesacross.transfers.requests.PublicFormEmails;
import com.filesacross.transfers.requests.PublicForms;
import com.filesacross.transfers.requests.PublicSigning;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.SigningMethod;
import io.quarkus.test.junit.QuarkusMock;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

/** Signing the form on the public page of a practice (Story 7.4). */
@ServerTest
class PageSigningTest {

  /** Of what was signed on a public page. */
  private static final String PACKS = "transfers.signing_pack p WHERE p.prepared_by IS NULL";

  private static final String REQUESTS =
      """
      SELECT concat_ws(' ', r.status, e.name, t.name, t.suburb)
      FROM transfers.request r JOIN transfers.signing_pack p ON p.id = r.pack_id
        LEFT JOIN transfers.typed_recipient t ON t.pack_id = r.pack_id AND t.id = r.typed_id
        LEFT JOIN transfers.directory_entry e ON e.id = r.entry_id
      WHERE p.prepared_by IS NULL ORDER BY 1\
      """;

  private static final List<List<Integer>> LINE =
      List.of(List.of(100, 200, 400, 100, 700, 300), List.of(800, 50));

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject EmailWorker emails;
  @Inject CleanUp cleanUp;
  @Inject DataSource dataSource;
  @Inject PublicBodies bodies;
  @Inject LinkKeys keys;
  @Inject Outbox outbox;
  @Inject FileVault files;
  @Inject RequestLifecycle lifecycle;
  @Inject PublicFormEmails formEmails;
  @Inject ObjectMapper json;

  private final FileStore folder = new LocalFileStore(StoredFiles.FOLDER, Clock.systemUTC());

  private Both both;
  private PageVisitor visitor;

  /** What was there before anybody signed. */
  private List<String> filesBefore;

  private int phones;

  @BeforeEach
  void oneIsOpen() {
    helper.startEmpty();
    both = practices.add();
    practices.checkCompletely(both.one(), "0255501199");
    practices.checkCompletely(both.other(), "0255501188");
    visitor = another();
    filesBefore = StoredFiles.names();
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private PageVisitor another() {
    return PageVisitor.of(both.one(), practices, helper);
  }

  private static PageVisitor forSomeoneElse(PageVisitor one) {
    return one.with(
        "signer",
        Map.of(
            "name", "Kim Wexcombe",
            "email", remember("kim@signer.example"),
            "phone", "0491 570 157",
            "authority", "PARENT"));
  }

  private UUID confirmedEntry(String name, String suburb) {
    var id = UUID.randomUUID();
    helper.asAdministrator(
        """
        INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing,
          needs_approval)
        VALUES ('%s', '%s', '%s', 'NSW', '02555077%02d', 'https://listing.example/x', false)\
        """
            .formatted(id, name, suburb, phones++));
    practices.confirmAddress(both.one(), id);
    return id;
  }

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  private String pack() {
    return one("SELECT p.id FROM " + PACKS);
  }

  private List<String> newFiles() {
    var names = new ArrayList<>(StoredFiles.names());
    names.removeAll(filesBefore);
    return names;
  }

  private String signedFile() {
    return new String(
        StoredFiles.read(
            one(
                """
                SELECT f.stored_name FROM core.stored_file f
                  JOIN transfers.signed_form s ON s.file_id = f.id
                WHERE s.device = 'PUBLIC_PAGE'\
                """)),
        UTF_8);
  }

  /** The emails after a signature, without the codes. */
  private List<Email> emailsAfterSigning() {
    emails.sendDue();
    return SentEmails.all().stream()
        .filter(email -> !email.text().contains("Your code is"))
        .toList();
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  /** Nothing of the practice, and no email to anybody. */
  private void assertNothingSigned() {
    for (var what :
        List.of(
            PACKS,
            "transfers.request WHERE status = 'NEW_FROM_WEBSITE'",
            "transfers.signed_form WHERE device = 'PUBLIC_PAGE'",
            "transfers.signer WHERE email = 'kim@signer.example'",
            "core.email WHERE template = 'PAGE_FORM_SIGNED'",
            "core.history WHERE type = 'SIGNING_FINISHED'",
            "core.page_confirmation WHERE used_at IS NOT NULL")) {
      assertThat(one("SELECT count(*) FROM " + what)).as(what).isEqualTo("0");
    }
  }

  private void assertSignedOnce() {
    for (var what :
        List.of(
            PACKS,
            "transfers.request WHERE status = 'NEW_FROM_WEBSITE'",
            "transfers.signed_form WHERE device = 'PUBLIC_PAGE'",
            "core.email WHERE template = 'PAGE_FORM_SIGNED'",
            "core.history WHERE type = 'SIGNING_FINISHED'",
            "core.page_confirmation WHERE used_at IS NOT NULL")) {
      assertThat(one("SELECT count(*) FROM " + what)).as(what).isEqualTo("1");
    }
  }

  /** An hour later, only what was signed is left. */
  private void assertOneFileAfterTheCleanUp() {
    clock.forward(Duration.ofMinutes(61));
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
    assertThat(newFiles()).hasSize(1);
    assertThat(signedFile()).contains("practice's public page");
  }

  // Stores that behave badly, as in SignedFormsTest.

  private class Store implements FileStore {

    void before() {}

    void after() {}

    @Override
    public void add(Place place, UUID name, byte[] content) {
      before();
      folder.add(place, name, content);
      after();
    }

    @Override
    public Optional<byte[]> read(Place place, UUID name, int most) {
      return folder.read(place, name, most);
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

  /** Until the end of the test. */
  private static void use(FileStore store) {
    QuarkusMock.installMockForType(store, FileStore.class);
  }

  /** Between the two transactions of a signature. */
  private void meanwhile(Runnable work) {
    use(
        new Store() {
          @Override
          void after() {
            use(folder);
            work.run();
          }
        });
  }

  private static TemporarilyUnavailableException down() {
    return new TemporarilyUnavailableException("The invented store is down");
  }

  // SIGN, TYPED_PRACTICE

  @Test
  void theRightCodeAndASignatureMakeOneRequestForEachOldPractice() {
    confirmedEntry("Kingfisher Medical", "Dubbo");
    visitor =
        visitor.with(
            "oldPractices",
            List.of(
                PageVisitor.typed("Typed Rooms", "Parkes"),
                PageVisitor.listed("Kingfisher Medical", "Dubbo"),
                PageVisitor.typed("Hill Rooms", "Orange")));
    visitor.confirm(emails);
    visitor.sign().then().statusCode(204);

    assertThat(helper.asAdministrator(REQUESTS))
        .containsExactly(
            "NEW_FROM_WEBSITE Hill Rooms Orange",
            "NEW_FROM_WEBSITE Kingfisher Medical",
            "NEW_FROM_WEBSITE Typed Rooms Parkes");
    assertThat(
            one(
                """
                SELECT concat_ws(' ', patient_name, date_of_birth, patient_email,
                  someone_else_signs, signed_at = '%s', practice_id = '%s')
                FROM %s\
                """
                    .formatted(clock.instant(), both.one().id(), PACKS)))
        .isEqualTo(PageVisitor.NAME + " 1961-04-23 " + PageVisitor.ADDRESS + " f t t");
    assertThat(newFiles()).hasSize(1);
    assertThat(signedFile())
        .contains(
            "Signed on the practice's public page. The email address was confirmed with a code.",
            PageVisitor.NAME,
            "Typed Rooms",
            "Hill Rooms",
            "Kingfisher Medical");
    assertThat(helper.history())
        .filteredOn(entry -> entry.contains("VISITOR"))
        .containsExactlyInAnyOrder(
            "REQUEST_STATUS_CHANGED VISITOR",
            "REQUEST_STATUS_CHANGED VISITOR",
            "REQUEST_STATUS_CHANGED VISITOR",
            "SIGNING_FINISHED VISITOR");
    assertThat(one("SELECT details ->> 'DEVICE' FROM core.history WHERE type = 'SIGNING_FINISHED'"))
        .isEqualTo("PUBLIC_PAGE");
    // Nobody checked the person, and no Old Practice is named as one that gets it.
    assertThat(
            one(
                "SELECT count(*) FROM transfers.signed_recipient WHERE pack_id = '%s'"
                    .formatted(pack())))
        .isEqualTo("0");
  }

  @Test
  void aDrawnSignatureCountsToo() {
    visitor.confirm(emails);
    var signature = visitor.signature(visitor.fingerprint());
    signature.keySet().removeAll(List.of("typedName", "ticked"));
    signature.put("method", "DRAWN");
    signature.put("strokes", LINE);
    visitor.send("signature", signature).then().statusCode(204);
    assertSignedOnce();
    assertThat(signedFile()).contains("<svg");
  }

  @Test
  void whoeverSignsForThePatientConfirmsTheirOwnAddress() {
    visitor = forSomeoneElse(visitor);
    visitor.confirm(emails);
    visitor.sign().then().statusCode(204);
    assertSignedOnce();
    assertThat(
            helper.asAdministrator(
                "SELECT name FROM transfers.signer WHERE pack_id = '" + pack() + "'"))
        .containsExactly("Kim Wexcombe");
    assertThat(emailsAfterSigning()).extracting(Email::to).containsExactly("kim@signer.example");
  }

  /** The code went to the Patient, and somebody else signs. */
  @Test
  void theAddressOfThePatientIsNotEnoughForSomebodyElse() {
    visitor.confirm(emails);
    assertRefused(forSomeoneElse(visitor).sign(), 409, "page-code-needed");
    assertNothingSigned();
  }

  @Test
  void aHelperStandsOnTheForm() {
    visitor = visitor.with("helper", "Kim Helper");
    visitor.confirm(emails);
    visitor.sign().then().statusCode(204);
    assertThat(one("SELECT helper_name FROM transfers.signed_form WHERE device = 'PUBLIC_PAGE'"))
        .isEqualTo("Kim Helper");
  }

  /** SAME_PERSON: whoever is known here already, and who isn't. */
  @Test
  void nobodyLearnsWhetherThePracticeKnowsThePerson() throws Exception {
    var all = new ArrayList<List<String>>();
    all.add(statementsOfSigning(visitor));
    all.add(statementsOfSigning(another()));
    all.add(statementsOfSigning(another().with("name", "Omar Tamsinworth")));
    assertThat(all.getFirst()).hasSizeGreaterThan(30);
    assertThat(all).allSatisfy(one -> assertThat(one).isEqualTo(all.getFirst()));
    var sent = emailsAfterSigning();
    assertThat(sent).hasSize(3);
    assertThat(sent).extracting(Email::text).containsOnly(sent.getFirst().text());
    assertThat(sent).extracting(Email::subject).containsOnly(sent.getFirst().subject());
  }

  private List<String> statementsOfSigning(PageVisitor one) throws Exception {
    one.confirm(emails);
    var signature = one.signature(one.fingerprint());
    var statements = new ArrayList<String>();
    var recording = new Transactions(RecordedStatements.in(dataSource, statements));
    var history = new History(clock);
    var pages = new PublicPages(recording, new Gate(), () -> true, bodies, history, clock);
    var forms =
        new PublicForms(pages, new PageSearches(recording, keys, clock), new FormWords(), clock);
    var signing =
        new PublicSigning(
            pages,
            new PageCodes(recording, pages, keys, outbox, clock),
            forms,
            files,
            lifecycle,
            formEmails,
            history,
            clock);
    var token = one.cookie().substring(one.cookie().indexOf("=1.") + 3);
    var visit = pages.find(both.one().publicPage(), token).orElseThrow();
    statements.clear();
    var answer =
        signing.sign(
            visit,
            token,
            json.convertValue(one.form(), PublicFormRequest.class).typed(),
            new SignFormRequest(
                    signature.get("fingerprint").toString(),
                    null,
                    null,
                    true,
                    SigningMethod.TYPED,
                    null,
                    signature.get("typedName").toString(),
                    true)
                .signature(),
            InetAddress.getByName(one.network()));
    assertThat(answer).containsInstanceOf(PublicSigning.Answer.Signed.class);
    return statements;
  }

  // Without the right code

  @Test
  void withoutACodeNothingIsSigned() {
    assertRefused(visitor.sign(), 409, "page-code-needed");
    visitor.ask().then().statusCode(200);
    assertRefused(visitor.sign(), 409, "page-code-needed");
    visitor.enter("000 000").then().statusCode(422);
    assertRefused(visitor.sign(), 409, "page-code-needed");
    assertNothingSigned();
    assertThat(newFiles()).isEmpty();
  }

  /** OTHER_ADDRESS, TWO_TABS, and another browser. */
  @Test
  void aConfirmationIsOnlyForThisAddressFormAndBrowser() {
    visitor.confirm(emails);
    assertRefused(
        visitor.with("email", remember("other@patient.example")).sign(), 409, "page-code-needed");
    assertRefused(
        visitor.with("form", UUID.randomUUID().toString()).sign(), 409, "page-code-needed");
    assertRefused(visitor.in(another().cookie()).sign(), 409, "page-code-needed");
    assertNothingSigned();
    visitor.sign().then().statusCode(204);
    assertSignedOnce();
  }

  /** The address was changed and changed back: it is the one that was confirmed. */
  @Test
  void onlyWhatWasConfirmedLastCounts() {
    visitor.confirm(emails);
    var other = visitor.with("email", remember("other@patient.example"));
    other.confirm(emails);
    other.sign().then().statusCode(204);
    assertSignedOnce();
    assertThat(emailsAfterSigning()).extracting(Email::to).containsExactly("other@patient.example");
  }

  @Test
  void aConfirmationLastsAnHour() {
    visitor.confirm(emails);
    helper.asAdministrator(
        "UPDATE core.page_confirmation SET confirmed_at = confirmed_at - interval '1 hour'");
    assertRefused(visitor.sign(), 409, "page-code-needed");
    assertNothingSigned();
    visitor.confirm(emails);
    visitor.sign().then().statusCode(204);
  }

  /** BACK_AGAIN */
  @Test
  void everythingButTheAddressCanBeCorrectedAfterTheCode() {
    visitor.confirm(emails);
    var corrected =
        visitor
            .with("dateOfBirth", "24/4/1961")
            .with("oldPractices", List.of(PageVisitor.typed("Hill Rooms", "Orange")));
    // What was read before isn't what would be signed.
    var old = visitor.fingerprint();
    corrected
        .sign(old)
        .then()
        .statusCode(409)
        .body("code", equalTo("public-form-changed"))
        .body("form.fingerprint", equalTo(corrected.fingerprint()));
    assertNothingSigned();
    corrected.sign().then().statusCode(204);
    assertThat(one("SELECT date_of_birth FROM " + PACKS)).isEqualTo("1961-04-24");
    assertThat(helper.asAdministrator(REQUESTS))
        .containsExactly("NEW_FROM_WEBSITE Hill Rooms Orange");
  }

  @Test
  void everythingThatIsMissingIsSaidAndNothingIsSigned() {
    visitor.confirm(emails);
    var signature = visitor.signature(visitor.fingerprint());
    signature.put("confirmed", false);
    signature.put("typedName", "Somebody Else");
    signature.put("ticked", false);
    var answer = visitor.send("signature", signature);
    assertRefused(answer, 422, "signature-wrong");
    assertThat(answer.jsonPath().getList("wrong")).hasSize(3);
    assertRefused(visitor.with("name", "").sign("0".repeat(64)), 422, "public-form-wrong");
    visitor.send("signature", "{}").then().statusCode(400).body("code", equalTo("bad-request"));
    assertNothingSigned();
    assertThat(newFiles()).isEmpty();
  }

  // TWICE

  @Test
  void pressedAgainAfterTheAnswerWasLost() {
    visitor.confirm(emails);
    var fingerprint = visitor.fingerprint();
    visitor.sign(fingerprint).then().statusCode(204);
    visitor.sign(fingerprint).then().statusCode(204);
    assertSignedOnce();
    assertThat(newFiles()).hasSize(1);
    assertThat(emailsAfterSigning()).hasSize(1);
    // Another browser hears nothing about it.
    assertRefused(visitor.in(another().cookie()).sign(fingerprint), 409, "page-code-needed");
  }

  @Test
  void twoPressesAtOnceSignOnce() throws Exception {
    visitor.confirm(emails);
    var fingerprint = visitor.fingerprint();
    Callable<Integer> sign = () -> visitor.sign(fingerprint).statusCode();
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.page_confirmation WHERE used_at IS NULL FOR UPDATE", sign, sign);
    assertThat(List.of(answers.getFirst().get(), answers.getLast().get()))
        .containsExactly(204, 204);
    assertSignedOnce();
    assertOneFileAfterTheCleanUp();
  }

  /** The second one is complete while the first one stores its file. */
  @Test
  void onePressOvertakesTheOther() {
    visitor.confirm(emails);
    var fingerprint = visitor.fingerprint();
    meanwhile(() -> visitor.sign(fingerprint).then().statusCode(204));
    visitor.sign(fingerprint).then().statusCode(204);
    assertSignedOnce();
    assertThat(newFiles()).hasSize(2);
    assertOneFileAfterTheCleanUp();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aStoreThatFailsLeavesNothingAndItCanBeSignedAgain(boolean isStored) {
    visitor.confirm(emails);
    use(
        new Store() {
          @Override
          void before() {
            if (!isStored) {
              throw down();
            }
          }

          @Override
          void after() {
            throw down();
          }
        });
    assertRefused(visitor.sign(), 503, "temporarily-unavailable");
    assertNothingSigned();
    use(folder);
    visitor.sign().then().statusCode(204);
    assertSignedOnce();
    assertThat(newFiles()).hasSize(isStored ? 2 : 1);
    assertOneFileAfterTheCleanUp();
  }

  /** Stopped at each step of the second transaction: all of it or nothing. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "transfers.signing_pack | prepared_by IS NOT NULL",
        "transfers.typed_recipient | name <> 'Typed Rooms'",
        "transfers.request | status <> 'NEW_FROM_WEBSITE'",
        "transfers.signed_form | device <> 'PUBLIC_PAGE'",
        "transfers.signer | name <> 'Kim Wexcombe'",
        "core.history | type <> 'SIGNING_FINISHED'",
        "core.email | template <> 'PAGE_FORM_SIGNED'",
        "core.page_confirmation | used_at IS NULL"
      })
  void whereverItStopsNothingIsThereAndItCanBeSignedAgain(String table, String fails) {
    visitor = forSomeoneElse(visitor);
    visitor.confirm(emails);
    helper.asAdministrator(
        "ALTER TABLE %s ADD CONSTRAINT fails CHECK (%s) NOT VALID".formatted(table, fails));
    try {
      visitor.sign().then().statusCode(500);
    } finally {
      helper.asAdministrator("ALTER TABLE %s DROP CONSTRAINT fails".formatted(table));
    }
    assertNothingSigned();
    assertThat(emailsAfterSigning()).isEmpty();
    visitor.sign().then().statusCode(204);
    assertSignedOnce();
    assertOneFileAfterTheCleanUp();
  }

  @Test
  void aStoreThatAlwaysFailsIsAskedOnlySoOften() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('unfinished-file.per-subject', 5)");
    visitor.confirm(emails);
    use(
        new Store() {
          @Override
          void before() {
            throw down();
          }
        });
    for (var count = 0; count < 5; count++) {
      assertRefused(visitor.sign(), 503, "temporarily-unavailable");
    }
    use(folder);
    assertRefused(visitor.sign(), 429, "too-many-tries");
    assertNothingSigned();
  }

  // CHANGED

  private void renameThePractice() {
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        UPDATE core.practice_identity SET name = 'Renamed Practice' WHERE practice_id = '%s';
        SET session_replication_role = DEFAULT\
        """
            .formatted(both.one().id()));
  }

  private static void useOtherWords() {
    var words = new Properties();
    try (var file =
        new InputStreamReader(
            FormWords.class.getResourceAsStream("form-words-3.properties"), UTF_8)) {
      words.load(file);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    words.setProperty("money", "These words are new.");
    QuarkusMock.installMockForType(new FormWords(4, words), FormWords.class);
  }

  @ParameterizedTest
  @CsvSource({"true, true", "true, false", "false, true", "false, false"})
  void whatChangedMustBeReadBeforeItIsSigned(boolean isTheName, boolean isBeforeTheFile) {
    Runnable change = isTheName ? this::renameThePractice : PageSigningTest::useOtherWords;
    visitor.confirm(emails);
    var fingerprint = visitor.fingerprint();
    if (isBeforeTheFile) {
      change.run();
    } else {
      meanwhile(change);
    }
    var answer = visitor.sign(fingerprint);
    assertRefused(answer, 409, "public-form-changed");
    answer
        .then()
        .body(
            isTheName ? "form.intro" : "form.know[1]",
            containsString(isTheName ? "Renamed Practice" : "These words are new."));
    assertNothingSigned();
    // The code still counts.
    visitor.sign(answer.jsonPath().getString("form.fingerprint")).then().statusCode(204);
    assertSignedOnce();
    assertThat(signedFile()).contains(isTheName ? "Renamed Practice" : "These words are new.");
  }

  // OFF_MEANWHILE, SUSPENDED_AFTER

  @ParameterizedTest
  @CsvSource({"true, true", "true, false", "false, true", "false, false"})
  void aPageThatIsClosedMeanwhileSignsNothing(boolean isSuspended, boolean isBeforeTheFile) {
    Runnable close =
        () -> {
          if (isSuspended) {
            practices.suspend(both.one());
          } else {
            practices.switchOff(both.one());
          }
        };
    visitor.confirm(emails);
    var fingerprint = visitor.fingerprint();
    if (isBeforeTheFile) {
      close.run();
    } else {
      meanwhile(close);
    }
    assertRefused(visitor.sign(fingerprint), 404, "page-not-available");
    assertNothingSigned();
  }

  @Test
  void afterASuspensionTheEmailStillArrives() {
    visitor.confirm(emails);
    visitor.sign().then().statusCode(204);
    practices.suspend(both.one());
    assertThat(emailsAfterSigning()).isEmpty();
    assertThat(helper.asAdministrator(REQUESTS))
        .containsExactly("NEW_FROM_WEBSITE Typed Rooms Parkes");
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    clock.forward(Duration.ofDays(1));
    assertThat(emailsAfterSigning()).hasSize(1);
  }

  // LEFT

  /** Whoever confirms and doesn't sign leaves nothing with the practice. */
  @Test
  void withoutASignatureThePracticeHasNothing() {
    visitor.confirm(emails);
    visitor.fingerprint();
    assertNothingSigned();
    for (var word : List.of(PageVisitor.ADDRESS, "Quillfeather", visitor.id())) {
      assertThat(helper.placesOf(word))
          .as(word)
          .allMatch(place -> place.startsWith("core.page_co"));
    }
    clock.forward(Duration.ofHours(2));
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
    assertThat(helper.placesOf(visitor.id())).isEmpty();
    visitor.sign("0".repeat(64)).then().statusCode(404);
  }

  // Where what was typed stands

  @Test
  void nothingThatWasTypedStandsWhereItDoesNotBelong() {
    var typed =
        Map.of(
            "Tamsinworth", List.of("transfers.signing_pack.patient_name"),
            "Fennimore", List.of("transfers.signing_pack.previous_name"),
            "1938-09-17", List.of("transfers.signing_pack.date_of_birth"),
            "omar@patient.example", List.of("transfers.signing_pack.patient_email"),
            "0491570313", List.of("transfers.signing_pack.patient_phone"),
            "Wexcombe", List.of("transfers.signer.name"),
            "kim@signer.example", List.of("transfers.signer.email"),
            "0491570157", List.of("transfers.signer.phone"),
            "Brindlewick",
                List.of("transfers.typed_recipient.name", "transfers.typed_recipient.name_words"),
            "Tarnmoor", List.of("transfers.typed_recipient.suburb"));
    typed.keySet().forEach(word -> remember(word));
    visitor =
        forSomeoneElse(visitor)
            .with("name", "Omar Tamsinworth")
            .with("previousName", "Omar Fennimore")
            .with("dateOfBirth", "17/9/1938")
            .with("email", "omar@patient.example")
            .with("phone", "0491 570 313")
            .with("oldPractices", List.of(PageVisitor.typed("Brindlewick Rooms", "Tarnmoor")));
    var logged = new ArrayList<String>();
    var listener =
        new Handler() {
          private final SimpleFormatter words = new SimpleFormatter();

          @Override
          public synchronized void publish(LogRecord line) {
            logged.add(words.format(line));
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };
    var answers = new ArrayList<Response>();
    Logger.getLogger("").addHandler(listener);
    try {
      Logger.getLogger("com.filesacross.invented").warning("Marker");
      var code = visitor.code(emails);
      answers.add(visitor.enter("000 000"));
      answers.add(visitor.enter(code));
      answers.add(visitor.sign("0".repeat(64)));
      answers.add(visitor.sign());
      emails.sendDue();
    } finally {
      Logger.getLogger("").removeHandler(listener);
    }
    assertThat(answers).extracting(Response::statusCode).containsExactly(422, 204, 409, 204);
    assertThat(logged).anyMatch(line -> line.contains("Marker"));
    var sent = SentEmails.all();
    assertThat(sent).hasSize(2);
    typed.forEach((word, places) -> {
      assertThat(helper.placesOf(word)).as(word).containsExactlyInAnyOrderElementsOf(places);
      assertThat(logged).as(word).noneMatch(line -> line.contains(word));
      assertThat(sent).as(word).noneMatch(email -> (email.subject() + email.text()).contains(word));
      for (var answer : answers) {
        assertThat(answer.getHeaders().toString()).as(word).doesNotContain(word);
      }
    });
    for (var birth : List.of("17/9/1938", "17 September 1938", "1938")) {
      assertThat(sent).noneMatch(email -> (email.subject() + email.text()).contains(birth));
    }
  }

  @Test
  void theEmailSaysThatNothingWasSentYet() {
    visitor.confirm(emails);
    visitor.sign().then().statusCode(204);
    var email = emailsAfterSigning().getFirst();
    assertThat(email.to()).isEqualTo(PageVisitor.ADDRESS);
    assertThat(email.text())
        .contains(
            "We will check the details first.", "Nothing has been sent to your old practice yet.")
        .doesNotContain("Typed Rooms", "Parkes", "1961", "Quillfeather", "http");
  }

  // Locks

  @Test
  void aStrangerNeverWaitsForThePractice() throws SQLException {
    visitor.confirm(emails);
    helper.whileHeld(
        "SELECT 1 FROM core.practice FOR NO KEY UPDATE",
        () -> visitor.sign().then().statusCode(204));
    assertSignedOnce();
  }

  @Test
  void aSlowStoreHoldsUpNobody() {
    visitor.confirm(emails);
    meanwhile(() -> {
      assertThat(
              one("SELECT count(*) FROM pg_stat_activity WHERE state LIKE 'idle in transaction%'"))
          .isEqualTo("0");
      helper.asAdministrator(
          """
          SELECT 1 FROM core.practice, core.page_visit, core.page_confirmation, core.stored_file
          FOR UPDATE NOWAIT\
          """);
    });
    visitor.sign().then().statusCode(204);
    assertSignedOnce();
  }
}
