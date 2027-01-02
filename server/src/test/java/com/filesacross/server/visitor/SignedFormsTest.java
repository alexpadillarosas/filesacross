package com.filesacross.server.visitor;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.RandomParts.withoutIds;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.files.FilePurpose.Place;
import com.filesacross.core.files.FileStore;
import com.filesacross.core.files.FileVault;
import com.filesacross.core.history.Actor;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.server.files.LocalFileStore;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.StoredFiles;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.FormWords;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import io.quarkus.test.junit.QuarkusMock;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

/**
 * The Patient signs on the practice's tablet (Story 2.9) or the own phone (Story 2.6), and the
 * practice opens what was signed.
 */
@ServerTest
class SignedFormsTest {

  /** With signs that mean something in a web page. */
  private static final String NAME = remember("Zoë <b>Invented & \"Signer\"</b>");

  private static final String TYPED = remember("zoe b INVENTED signer b");
  private static final String EMAIL = remember("zoe.signer@patient.example");
  private static final String PRACTICE_PHONE = remember("0255501199");

  private static final List<List<Integer>> LINE =
      List.of(List.of(100, 200, 400, 100, 700, 300), List.of(800, 50));

  /** While another transaction holds it, every change of the practice waits. */
  private static final String PRACTICE_LOCK =
      "SELECT 1 FROM core.practice WHERE abn = '%s' FOR UPDATE".formatted(TwoPractices.ABN);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject CleanUp cleanUp;
  @Inject FileVault files;
  @Inject EmailWorker emails;

  private final FileStore folder = new LocalFileStore(StoredFiles.FOLDER, Clock.systemUTC());

  private Both both;
  private Person staff;
  private String session;
  private String pack;
  private String first;

  /** The Request to the second Old Practice. */
  private String second;

  /** The form that the tablet has open. */
  private String form;

  /** Its cookie. */
  private String visitor;

  @BeforeEach
  void aFormThatIsRead() {
    helper.startEmpty();
    both = practices.add();
    practices.nothingIsSigned();
    practices.check(both.one(), PRACTICE_PHONE);
    staff = practices.person(both.one(), "STAFF");
    session = practices.sessionOf(staff);
    pack = both.one().signingPack().toString();
    first = both.one().request().toString();
    second =
        helper
            .asAdministrator(
                """
                INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
                  created_at, practice_id)
                SELECT gen_random_uuid(), pack_id, '%s', 'QQQ-QQQ', status, status_since, created_at,
                  practice_id FROM transfers.request WHERE id = '%s' RETURNING id\
                """
                    .formatted(both.other().directoryEntry(), first))
            .getFirst();
    helper.asAdministrator(
        """
        UPDATE transfers.signing_pack SET patient_name = '%s', patient_email = '%s',
          appointment_date = '2027-02-03' WHERE id = '%s'\
        """
            .formatted(NAME, EMAIL, pack));
    openForm();
    helper.asAdministrator("TRUNCATE core.history");
  }

  /** The Patient gave the right date of birth already. */
  private void openForm() {
    visitor = practices.openForm(both.one());
    form = both.one().openForm().toString();
    helper.asAdministrator(
        "UPDATE core.visitor_session SET ends_at = started_at + interval '5 minutes'");
  }

  @AfterEach
  void asBefore() {
    clock.runNormally();
  }

  // What the tablet does.

  private Response visit(String path, Object body) {
    var request =
        Sites.on(VISITOR_HOST)
            .header("Origin", VISITOR_ORIGIN)
            .header("Cookie", SignInHelper.VISITOR + "=" + visitor);
    if (body != null) {
      request.contentType("application/json").body(body);
    }
    return request.post("/api/visitor/forms/" + path);
  }

  private Response look() {
    return Sites.on(VISITOR_HOST)
        .header("Cookie", SignInHelper.VISITOR + "=" + visitor)
        .get("/api/visitor/forms/" + form);
  }

  private JsonPath says() {
    var answer = look();
    answer.then().statusCode(200).body("says.name", equalTo(NAME));
    return answer.jsonPath().setRootPath("says");
  }

  private Map<String, Object> drawn() {
    return new HashMap<>(
        Map.of(
            "fingerprint",
            says().getString("fingerprint"),
            "confirmed",
            true,
            "method",
            "DRAWN",
            "strokes",
            LINE));
  }

  private Map<String, Object> typed(String name) {
    return new HashMap<>(
        Map.of(
            "fingerprint",
            says().getString("fingerprint"),
            "confirmed",
            true,
            "method",
            "TYPED",
            "typedName",
            name,
            "ticked",
            true));
  }

  private Response sign(Map<String, Object> signature) {
    return visit(form + "/sign", signature);
  }

  /** What the page asks when it doesn't know. */
  private boolean wasSigned() {
    var answer = visit("signed", Map.of("form", form));
    answer.then().statusCode(200);
    assertThat(answer.jsonPath().getMap("").keySet()).containsExactly("signed");
    return answer.jsonPath().getBoolean("signed");
  }

  // What Staff do.

  private String staffPath(String what) {
    return "/api/staff/practices/%s/signing-packs/%s%s".formatted(both.one().id(), pack, what);
  }

  private Response openSigned() {
    return postIn(session, staffPath("/signed-form/open"), Map.of("openedBy", staff.email()));
  }

  private String stage() {
    return getIn(session, staffPath("/form")).jsonPath().getString("stage");
  }

  private Response openRequest(String request) {
    var answer =
        postIn(
            session,
            "/api/staff/practices/%s/requests/%s/open".formatted(both.one().id(), request),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    return answer;
  }

  private void move(String request, Status to, ClosedReason reason) {
    transactions.run(
        PracticeScope.of(both.one().id()),
        connection -> {
          lifecycle.change(
              connection, Actor.person(staff.id()), UUID.fromString(request), to, reason);
          return null;
        });
  }

  // What is stored.

  private List<String> statuses() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', r.status, p.signed_at IS NOT NULL) FROM transfers.request r
        JOIN transfers.signing_pack p ON p.id = r.pack_id WHERE p.id = '%s' ORDER BY r.status\
        """
            .formatted(pack));
  }

  private List<String> signedForms() {
    return helper.asAdministrator("SELECT pack_id || ' ' || method FROM transfers.signed_form");
  }

  private List<String> fileStates() {
    return helper.asAdministrator("SELECT state FROM core.stored_file ORDER BY state");
  }

  /** The name in the store of the one Signed Form. */
  private String storedName() {
    return helper
        .asAdministrator(
            """
            SELECT stored_name FROM core.stored_file f
            JOIN transfers.signed_form s ON s.file_id = f.id\
            """)
        .getFirst();
  }

  private void assertNothingSigned() {
    assertThat(signedForms()).isEmpty();
    assertThat(statuses()).containsExactly("WAITING_FOR_SIGNATURE f", "WAITING_FOR_SIGNATURE f");
    assertThat(helper.history()).noneMatch(entry -> entry.startsWith("SIGNING_FINISHED"));
    assertThat(wasSigned()).isFalse();
  }

  private void assertSignedOnce(String method) {
    assertThat(signedForms()).containsExactly(pack + " " + method);
    assertThat(statuses()).containsExactly("READY_TO_SEND t", "READY_TO_SEND t");
    assertThat(helper.history().stream().filter("SIGNING_FINISHED VISITOR"::equals)).hasSize(1);
    assertThat(wasSigned()).isTrue();
    look().then().statusCode(401).body("code", equalTo("not-signed-in"));
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
    assertThat(answer.asString()).doesNotContain("Zo", EMAIL, "Invented", "Shared", "1961");
  }

  /** The clean-up of an hour later. */
  private void cleanUpLater() {
    clock.forward(Duration.ofMinutes(61));
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
  }

  // Stores that behave badly.

  /** Does something else before or after it stores a file. */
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

  private void meanwhile(Runnable work) {
    use(
        new Store() {
          @Override
          void after() {
            work.run();
          }
        });
  }

  private static TemporarilyUnavailableException down() {
    return new TemporarilyUnavailableException("The invented store is down");
  }

  // SIGN_DRAWN

  @Test
  void aDrawnSignatureSignsEveryRequestAtOnce() throws Exception {
    var says = says();
    clock.forward(Duration.ofSeconds(90));
    sign(drawn()).then().statusCode(204);

    assertSignedOnce("DRAWN");
    assertThat(stage()).isEqualTo("SIGNED");
    assertThat(helper.history())
        .containsExactlyInAnyOrder(
            "SIGNING_FINISHED VISITOR",
            "REQUEST_STATUS_CHANGED VISITOR",
            "REQUEST_STATUS_CHANGED VISITOR");
    assertThat(
            helper.asAdministrator(
                """
                SELECT DISTINCT concat_ws(' ', p.signed_at = s.signed_at, s.signed_at, s.words,
                  r.status_since = s.signed_at)
                FROM transfers.signing_pack p JOIN transfers.signed_form s ON s.pack_id = p.id
                  JOIN transfers.request r ON r.pack_id = p.id\
                """))
        .containsExactly("t 2026-12-24 01:01:30+00 3 t");

    var file = StoredFiles.read(storedName());
    assertThat(
            helper.asAdministrator(
                "SELECT encode(hash, 'hex') || ' ' || size || ' ' || state FROM core.stored_file"))
        .containsExactly(sha256(file) + " " + file.length + " STORED");
    assertThat(StoredFiles.names()).containsExactly(storedName());

    var page = pageIn(file);
    assertHasEveryWord(page, says);
    var signature = textOf(page, "signature");
    assertThat(signature)
        .contains(
            NAME,
            "23 April 1961",
            "Is this right?",
            "Yes, this is right",
            says.getString("agreement"),
            "Drawn on the screen",
            "The tablet of the practice",
            "24 December 2026, 12:01:30",
            "Australia/Sydney, UTC+11:00",
            "2026-12-24T01:01:30Z",
            pack)
        .doesNotContain("This is my signature");
    var path = (Element) page.getElementsByTagName("path").item(0);
    assertThat(path.getAttribute("d")).isEqualTo("M100 200L400 100L700 300M800 50l0 0");
    // What only the practice knows.
    var all = page.getDocumentElement().getTextContent();
    assertThat(all)
        .doesNotContain("QQQ-QQQ", "3 February", "Invented note", both.one().note() + "");
    assertThat(withoutIds(all)).doesNotContain("2027");
  }

  /** In the time of the practice, which isn't the one of the server or of Sydney. */
  @Test
  void theTimeIsTheOneOfThePractice() throws Exception {
    helper.asAdministrator(
        "UPDATE core.practice SET state = 'WA', time_zone = 'Australia/Perth' WHERE id = '%s'"
            .formatted(both.one().id()));
    sign(drawn()).then().statusCode(204);
    assertThat(textOf(pageIn(StoredFiles.read(storedName())), "signature").lines())
        .contains(
            "Time24 December 2026, 9:00:00 AM (Australia/Perth, UTC+08:00)",
            "The same time in UTC2026-12-24T01:00:00Z");
  }

  /** The file is a web page that also a strict reader understands, so nothing broke out of it. */
  private static Document pageIn(byte[] file) throws Exception {
    var factory = DocumentBuilderFactory.newInstance();
    factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
    var page = factory.newDocumentBuilder().parse(new ByteArrayInputStream(file));
    for (var active : List.of("script", "b" + "ase", "link", "img", "a", "form", "iframe")) {
      assertThat(page.getElementsByTagName(active).getLength()).as(active).isZero();
    }
    assertThat(new String(file, UTF_8))
        .startsWith("<!DOCTYPE html>")
        .contains("default-src 'none'")
        .doesNotContain(NAME, "http-equiv=\"refresh\"", "javascript:");
    return page;
  }

  private static String textOf(Document page, String id) {
    for (var name : List.of("div", "section")) {
      var element = (Element) page.getElementsByTagName(name).item(0);
      if (element.getAttribute("id").equals(id)) {
        return element.getTextContent();
      }
    }
    throw new AssertionError("The file has no part " + id);
  }

  /** All of them, in the order of the screen, and nothing between them. */
  private static void assertHasEveryWord(Document page, JsonPath says) {
    var words = new ArrayList<String>();
    words.add(says.getString("intro"));
    words.add(says.getString("detailsHeading"));
    for (var number = 0; number < says.getList("details").size(); number++) {
      words.add(says.getString("details[" + number + "].label"));
      words.add(says.getString("details[" + number + "].value"));
    }
    words.add(says.getString("agreeHeading"));
    words.addAll(says.getList("oldPractices", String.class));
    words.add(says.getString("knowHeading"));
    words.addAll(says.getList("know", String.class));
    assertThat(textOf(page, "text").strip().lines().filter(line -> !line.isBlank()).toList())
        .containsExactlyElementsOf(words);
  }

  private static String sha256(byte[] content) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
  }

  /** What Staff see afterwards. */
  @Test
  void staffSeeThatItIsSigned() {
    sign(drawn()).then().statusCode(204);
    for (var request : List.of(first, second)) {
      openRequest(request)
          .then()
          .body("status", equalTo("READY_TO_SEND"))
          .body("signedForm.method", equalTo("DRAWN"))
          .body("signedForm.device", equalTo("TABLET"))
          .body("signedForm.at", equalTo("2026-12-24T01:00:00Z"))
          .body("history.find { it.event == 'SIGNING_FINISHED' }.method", equalTo("DRAWN"))
          .body("history.find { it.event == 'SIGNING_FINISHED' }.device", equalTo("TABLET"))
          .body("history.find { it.event == 'SIGNING_FINISHED' }.actor", equalTo("VISITOR"));
    }
    postIn(session, staffPath("/form/code"), Map.of("typedBy", staff.email(), "device", "PHONE"))
        .then()
        .statusCode(409)
        .body("code", equalTo("pack-signed"));
  }

  // SIGNED on the phone (Story 2.6)

  /** Only the code decides which device it is, and nothing that a browser sends. */
  @ParameterizedTest
  @ValueSource(strings = {"DRAWN", "TYPED"})
  void whatIsSignedOnThePhoneSaysSo(String method) throws Exception {
    openFormOnThePhone();
    var says = says();
    var signature = method.equals("DRAWN") ? drawn() : typed(TYPED);
    signature.put("device", "TABLET");
    sign(signature).then().statusCode(204);
    assertSignedOnce(method);
    var page = pageIn(StoredFiles.read(storedName()));
    assertHasEveryWord(page, says);
    assertThat(textOf(page, "signature"))
        .contains("DeviceThe patient's own phone")
        .doesNotContain("tablet");
    assertThat(helper.asAdministrator("SELECT device FROM transfers.signed_form"))
        .containsExactly("PHONE");
    openRequest(first)
        .then()
        .body("signedForm.device", equalTo("PHONE"))
        .body("history.find { it.event == 'SIGNING_FINISHED' }.device", equalTo("PHONE"));
    getIn(session, staffPath("/form"))
        .then()
        .body("stage", equalTo("SIGNED"))
        .body("device", equalTo("PHONE"));
  }

  /** With a code that Staff show for a phone, as it really happens. */
  private void openFormOnThePhone() {
    // The code for the tablet came before this one.
    clock.forward(Duration.ofSeconds(1));
    var code =
        postIn(
            session, staffPath("/form/code"), Map.of("typedBy", staff.email(), "device", "PHONE"));
    code.then().statusCode(200);
    var token = remember(code.jsonPath().getString("address").split("#form=")[1]);
    var opened = visit("open", Map.of("code", token));
    opened.then().statusCode(200).body("device", equalTo("PHONE"));
    form = opened.jsonPath().getString("form");
    visitor = remember(opened.getCookie(SignInHelper.VISITOR));
    visit(form + "/date-of-birth", Map.of("dateOfBirth", "23/4/1961")).then().statusCode(200);
    helper.asAdministrator("TRUNCATE core.history");
  }

  /** The release before this one names no device, and it knows only tablets. */
  @Test
  void whatWasSignedBeforeThereWerePhonesIsFromTheTablet() {
    sign(drawn()).then().statusCode(204);
    var before = StoredFiles.read(storedName());
    helper.asAdministrator(
        """
        CREATE TEMP TABLE earlier AS SELECT * FROM transfers.signed_form;
        DELETE FROM transfers.signed_form;
        INSERT INTO transfers.signed_form (pack_id, practice_id, file_id, method, words, signed_at)
        SELECT pack_id, practice_id, file_id, method, words, signed_at FROM earlier;
        DROP TABLE earlier\
        """);
    openRequest(first).then().body("signedForm.device", equalTo("TABLET"));
    var opened = openSigned();
    opened.then().statusCode(200);
    assertThat(opened.asByteArray()).isEqualTo(before);
    // And nothing is ever from a device that isn't known.
    assertThatThrownBy(
            () -> helper.asAdministrator("UPDATE transfers.signed_form SET device = 'OTHER'"))
        .hasMessageContaining("signed_form_device_check");
  }

  // SIGN_TYPED

  @Test
  void aTypedNameSignsInTheSameWay() throws Exception {
    var says = says();
    sign(typed(TYPED)).then().statusCode(204);
    assertSignedOnce("TYPED");
    var page = pageIn(StoredFiles.read(storedName()));
    assertHasEveryWord(page, says);
    assertThat(textOf(page, "signature"))
        .contains(TYPED, "This is my signature", "Name typed")
        .doesNotContain("Drawn");
    assertThat(page.getElementsByTagName("path").getLength()).isZero();
  }

  // NOT_CONFIRMED and EMPTY

  @Test
  void everythingThatIsMissingIsSaidTogether() {
    var signature = typed("Somebody Else");
    signature.put("confirmed", false);
    signature.put("ticked", false);
    assertMissing(signature, "NOT_CONFIRMED", "OTHER_NAME", "NOT_TICKED");
    signature.put("typedName", " \u200b ");
    assertMissing(signature, "NOT_CONFIRMED", "NAME_MISSING", "NOT_TICKED");
    signature.putAll(Map.of("confirmed", true, "ticked", true, "typedName", "a".repeat(201)));
    assertMissing(signature, "OTHER_NAME");
    assertMissing(typed("Zoë Invented"), "OTHER_NAME");

    signature = drawn();
    for (var nothing :
        List.of(
            List.of(),
            List.of(List.of(500, 200)),
            List.of(List.of(500, 200, 520, 210)),
            List.of(List.of(1, 1), List.of(999, 399)))) {
      signature.put("strokes", nothing);
      assertMissing(signature, "NOT_DRAWN");
    }
    signature.put("confirmed", false);
    assertMissing(signature, "NOT_CONFIRMED", "NOT_DRAWN");

    assertNothingSigned();
    // A mistake never reaches the store.
    assertThat(fileStates()).isEmpty();
    assertThat(StoredFiles.names()).isEmpty();
    sign(drawn()).then().statusCode(204);
  }

  private void assertMissing(Map<String, Object> signature, String... wrong) {
    var answer = sign(signature);
    assertRefused(answer, 422, "signature-wrong");
    assertThat(answer.jsonPath().getList("wrong", String.class)).containsExactlyInAnyOrder(wrong);
  }

  /** What our own page never sends. */
  @Test
  void whatIsNoDrawingIsRefused() {
    var signature = drawn();
    for (var strokes :
        Arrays.<Object>asList(
            null,
            "M0 0L9 9",
            List.of(List.of()),
            List.of(List.of(1, 2, 3)),
            List.of(List.of(1, 401, 500, 1)),
            List.of(List.of(-1, 1, 500, 1)),
            List.of(List.of(1001, 1, 500, 1)),
            List.of(List.of("1", "\"/><script>", 500, 1)),
            Arrays.asList(List.of(1, 1, 500, 1), null),
            List.of(Arrays.asList(1, 1, null, 1)),
            java.util.Collections.nCopies(201, List.of(1, 1, 500, 1)),
            List.of(java.util.Collections.nCopies(10_002, 1)))) {
      signature.put("strokes", strokes);
      assertRefused(sign(signature), 400, "bad-request");
    }
    for (var missing : List.of("fingerprint", "confirmed", "method")) {
      var part = drawn();
      part.remove(missing);
      assertRefused(sign(part), 400, "bad-request");
    }
    for (var missing : List.of("typedName", "ticked")) {
      var part = typed(TYPED);
      part.remove(missing);
      assertRefused(sign(part), 400, "bad-request");
    }
    assertNothingSigned();
    assertThat(fileStates()).isEmpty();
  }

  /** As much as the page can send is accepted, and is far from the longest request. */
  @Test
  void theLongestDrawingCanBeSigned() {
    var signature = drawn();
    signature.put(
        "strokes",
        java.util.Collections.nCopies(
            200,
            java.util.Collections.nCopies(25, List.of(1000, 400)).stream()
                .flatMap(List::stream)
                .toList()));
    // All of them at one point, so it is no signature yet, but no mistake either.
    assertMissing(signature, "NOT_DRAWN");
    var most = new ArrayList<List<Integer>>();
    for (var number = 0; number < 200; number++) {
      var stroke = new ArrayList<Integer>();
      for (var point = 0; point < 25; point++) {
        stroke.addAll(List.of(point * 40, number * 2));
      }
      most.add(stroke);
    }
    signature.put("strokes", most);
    sign(signature).then().statusCode(204);
    openSigned().then().statusCode(200);
  }

  // STORAGE_DOWN

  @Test
  void whileTheStoreIsDownNothingIsSignedAndItCanBeTriedAgain() {
    use(
        new Store() {
          @Override
          void before() {
            throw down();
          }
        });
    assertRefused(sign(drawn()), 503, "temporarily-unavailable");
    assertNothingSigned();
    // The form is still open, and what was given counts.
    look().then().statusCode(200).body("says.name", equalTo(NAME));

    use(folder);
    sign(drawn()).then().statusCode(204);
    assertSignedOnce("DRAWN");
    cleanUpLater();
    assertThat(fileStates()).containsExactly("STORED");
    openSigned().then().statusCode(200);
  }

  /** The store did its work, but nobody heard. */
  @Test
  void aFileThatNobodyHeardOfIsNoSignedFormAndIsRemoved() {
    meanwhile(() -> {
      throw down();
    });
    assertRefused(sign(drawn()), 503, "temporarily-unavailable");
    assertNothingSigned();
    assertThat(StoredFiles.names()).hasSize(1);
    use(folder);
    sign(drawn()).then().statusCode(204);
    assertThat(StoredFiles.names()).hasSize(2);

    helper.asAdministrator("DELETE FROM core.job");
    clock.forward(Duration.ofMinutes(59));
    cleanUp.runDue();
    assertThat(StoredFiles.names()).hasSize(2);
    cleanUpLater();
    assertThat(StoredFiles.names()).containsExactly(storedName());
    assertThat(fileStates()).containsExactly("STORED");
  }

  /** Stored, and then the database failed or somebody restarted the server. */
  @Test
  void aFileWhoseTransactionFailedIsRemovedToo() {
    helper.asAdministrator(
        """
        ALTER TABLE transfers.signed_form ADD CONSTRAINT fails CHECK (method <> 'DRAWN') NOT VALID\
        """);
    try {
      sign(drawn()).then().statusCode(500);
    } finally {
      helper.asAdministrator("ALTER TABLE transfers.signed_form DROP CONSTRAINT fails");
    }
    assertNothingSigned();
    look().then().statusCode(200);
    assertThat(fileStates()).containsExactly("STORING");
    cleanUpLater();
    assertThat(fileStates()).isEmpty();
    assertThat(StoredFiles.names()).isEmpty();
  }

  /** Others go on while it is slow: it holds no lock, and no connection to the database. */
  @Test
  void aSlowStoreHoldsUpNobody() {
    meanwhile(() -> {
      assertThat(
              helper.asAdministrator(
                  "SELECT count(*) FROM pg_stat_activity WHERE state LIKE 'idle in transaction%'"))
          .containsExactly("0");
      helper.asAdministrator(
          """
          SELECT 1 FROM core.practice, transfers.signing_pack, transfers.request, core.access_grant,
            core.visitor_session, core.stored_file FOR UPDATE NOWAIT\
          """);
    });
    sign(drawn()).then().statusCode(204);
    assertSignedOnce("DRAWN");
  }

  /** Each press can leave a file, so there is a limit. */
  @Test
  void aStoreThatAlwaysFailsIsAskedOnlySoOften() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('unfinished-file.per-subject', 5)");
    var signature = drawn();
    use(
        new Store() {
          @Override
          void before() {
            throw down();
          }
        });
    for (var count = 0; count < 5; count++) {
      assertRefused(sign(signature), 503, "temporarily-unavailable");
    }
    use(folder);
    assertRefused(sign(signature), 429, "too-many-tries");
    assertNothingSigned();
    assertThat(fileStates()).hasSize(5);

    cleanUpLater();
    assertThat(fileStates()).isEmpty();
    openForm();
    sign(signature).then().statusCode(204);
  }

  // ANSWER_LOST

  @Test
  void pressedAgainAfterTheAnswerWasLost() {
    var signature = drawn();
    assertThat(wasSigned()).isFalse();
    sign(signature).then().statusCode(204);
    assertRefused(sign(signature), 401, "not-signed-in");
    assertSignedOnce("DRAWN");
    assertThat(StoredFiles.names()).hasSize(1);
    // Also an hour later, on a tablet that lay in a drawer.
    clock.forward(Duration.ofHours(1));
    assertThat(wasSigned()).isTrue();
  }

  /** The page first leaves the form, and only then asks. The clean-up can come in between. */
  @Test
  void whoeverLeavesFirstStillHearsThatItWasSigned() {
    sign(drawn()).then().statusCode(204);
    visit("leave", Map.of("form", form)).then().statusCode(204);
    assertThat(wasSigned()).isTrue();

    helper.asAdministrator("DELETE FROM core.job");
    clock.forward(Duration.ofMinutes(10));
    cleanUp.runDue();
    assertThat(helper.asAdministrator("SELECT count(done_at) FROM core.job")).containsExactly("2");
    assertThat(wasSigned()).isTrue();
  }

  /** So "no" never means that nothing is signed. */
  @Test
  void afterADayNobodyKnowsHereWhetherItWasSigned() {
    sign(drawn()).then().statusCode(204);
    helper.asAdministrator("DELETE FROM core.job");
    clock.forward(Duration.ofHours(25));
    cleanUp.runDue();
    assertThat(wasSigned()).isFalse();
    assertThat(signedForms()).hasSize(1);
  }

  /** Whether something was signed is said only to the browser that did it. */
  @Test
  void nobodyElseHearsWhetherItWasSigned() {
    sign(drawn()).then().statusCode(204);
    var own = visitor;
    for (var other : List.of("invented", "", practices.openForm(both.other()))) {
      visitor = other;
      assertThat(wasSigned()).isFalse();
    }
    visitor = own;
    for (var other : List.of(both.other().openForm() + "", pack, UUID.randomUUID() + "")) {
      form = other;
      assertThat(wasSigned()).isFalse();
    }
    assertRefused(visit("signed", Map.of()), 400, "bad-request");
    form = both.one().openForm().toString();
    assertThat(wasSigned()).isTrue();
  }

  /** Otherwise the answer would be "no" just before the form is signed. */
  @Test
  void whoeverAsksWhileItIsBeingSignedWaits() throws Exception {
    var signature = drawn();
    var answers =
        helper.<Object>whileLocked(
            "LOCK TABLE transfers.signed_form IN EXCLUSIVE MODE",
            () -> sign(signature).statusCode(),
            this::wasSigned);
    assertThat(answers.get(0).get()).isEqualTo(204);
    assertThat(answers.get(1).get()).isEqualTo(true);
  }

  // TWICE

  @Test
  void twoPressesAtOnceMakeOneSignedForm() throws Exception {
    var signature = drawn();
    var answers = helper.whileLocked(PRACTICE_LOCK, () -> sign(signature), () -> sign(signature));
    assertOneOfTwo(answers);
  }

  /** Also when both had stored their file already. */
  @Test
  void twoStoredFilesMakeOneSignedForm() throws Exception {
    var together = new CyclicBarrier(2);
    meanwhile(() -> {
      try {
        together.await(20, TimeUnit.SECONDS);
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    });
    var signature = drawn();
    var typed = typed(TYPED);
    try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
      assertOneOfTwo(
          List.of(callers.submit(() -> sign(signature)), callers.submit(() -> sign(typed))));
    }
    assertThat(StoredFiles.names()).hasSize(2);
    var signed = StoredFiles.read(storedName());
    cleanUpLater();
    assertThat(StoredFiles.names()).containsExactly(storedName());
    assertThat(openSigned().asByteArray()).isEqualTo(signed);
  }

  private void assertOneOfTwo(List<Future<Response>> answers) throws Exception {
    var statuses = new ArrayList<Integer>();
    for (var answer : answers) {
      statuses.add(answer.get().statusCode());
    }
    assertThat(statuses).containsExactlyInAnyOrder(204, 401);
    assertThat(signedForms()).hasSize(1);
    assertThat(statuses()).containsExactly("READY_TO_SEND t", "READY_TO_SEND t");
    assertThat(wasSigned()).isTrue();
    assertThat(helper.history().stream().filter("SIGNING_FINISHED VISITOR"::equals)).hasSize(1);
  }

  // The clean-up and a file that is just being linked

  /**
   * Only the part that removes files, because the clean-up waits for the practice before it, and
   * that is held here. Somebody can begin to sign between the two.
   */
  @Test
  void theCleanUpLeavesAFileThatIsJustBeingLinked() throws Exception {
    var signature = drawn();
    helper.asAdministrator("DELETE FROM core.job");
    helper
        .whileOneWaits(
            "LOCK TABLE transfers.signed_form IN EXCLUSIVE MODE",
            () -> sign(signature),
            () -> {
              clock.forward(Duration.ofHours(2));
              files.removeUnfinished(
                  PracticeScope.of(both.one().id()), clock.instant().plus(Duration.ofMinutes(1)));
              assertThat(StoredFiles.names()).hasSize(1);
            })
        .then()
        .statusCode(204);
    cleanUp.runDue();
    assertSignedOnce("DRAWN");
    openSignedAfterHours().then().statusCode(200);
  }

  private Response openSignedAfterHours() {
    session = practices.sessionOf(staff);
    return openSigned();
  }

  /** The other way round: what the clean-up has begun to remove can't be signed any more. */
  @Test
  void aFileThatIsBeingRemovedIsNeverLinked() {
    meanwhile(() -> helper.asAdministrator("UPDATE core.stored_file SET state = 'REMOVING'"));
    assertRefused(sign(drawn()), 503, "temporarily-unavailable");
    assertNothingSigned();
    look().then().statusCode(200);
    use(folder);
    sign(drawn()).then().statusCode(204);
    assertSignedOnce("DRAWN");
  }

  // CHANGED

  @Test
  void onlyWhatWasOnTheScreenCanBeSigned() {
    var signature = drawn();
    helper.asAdministrator(
        "UPDATE transfers.signing_pack SET patient_phone = '0491570157', version = 2 WHERE id = '%s'"
            .formatted(pack));
    assertRefused(sign(signature), 409, "pack-changed");
    assertNothingSigned();
    look().then().body("says.version", equalTo(2));
    assertThat(fileStates()).isEmpty();
    sign(drawn()).then().statusCode(204);
  }

  /** An appointment isn't on the form, so another one changes nothing that is signed. */
  @Test
  void whatIsNotOnTheFormStopsNoSignature() {
    var signature = drawn();
    helper.asAdministrator(
        """
        UPDATE transfers.signing_pack SET appointment_date = '2027-03-04', version = 2
        WHERE id = '%s'\
        """
            .formatted(pack));
    sign(signature).then().statusCode(204);
    assertSignedOnce("DRAWN");
  }

  /** Between the two transactions, while the file is on its way. */
  @Test
  void aChangeWhileItIsStoredIsNotSigned() {
    var signature = drawn();
    meanwhile(() ->
        helper.asAdministrator(
            """
            UPDATE transfers.signing_pack SET patient_phone = '0491570157', version = 2
            WHERE id = '%s'\
            """
                .formatted(pack)));
    assertRefused(sign(signature), 409, "pack-changed");
    assertNothingSigned();
    look().then().statusCode(200).body("says.version", equalTo(2));
  }

  // New words

  private static Properties otherWords() throws IOException {
    var words = new Properties();
    try (var file =
        new InputStreamReader(
            FormWords.class.getResourceAsStream("form-words-3.properties"), UTF_8)) {
      words.load(file);
    }
    words.setProperty("money", "These words are new.");
    return words;
  }

  /** A new release is started while the form is open, so the words on the screen are old ones. */
  @Test
  void newWordsMustBeReadBeforeTheyAreSigned() throws Exception {
    var signature = drawn();
    QuarkusMock.installMockForType(new FormWords(4, otherWords()), FormWords.class);
    assertRefused(sign(signature), 409, "pack-changed");
    assertNothingSigned();
    // The same version of the details, but other words.
    look()
        .then()
        .body("says.version", equalTo(1))
        .body("says.know[1]", equalTo("These words are new."));
    sign(drawn()).then().statusCode(204);
    assertThat(helper.asAdministrator("SELECT words FROM transfers.signed_form"))
        .containsExactly("4");
    assertThat(new String(StoredFiles.read(storedName()), UTF_8)).contains("These words are new.");
  }

  @Test
  void whatWasSignedWithEarlierWordsStaysAsItWas() throws Exception {
    sign(drawn()).then().statusCode(204);
    var signed = StoredFiles.read(storedName());
    QuarkusMock.installMockForType(new FormWords(4, otherWords()), FormWords.class);
    assertThat(openSigned().asByteArray()).isEqualTo(signed);
    assertThat(new String(signed, UTF_8)).contains("FilesAcross never asks you for money.");
  }

  /**
   * What each version says. A line here never changes, because somebody may have signed those
   * words.
   */
  @Test
  void theWordsOfAVersionNeverChange() throws Exception {
    var versions =
        Map.of(
            1,
            "3b8d80e7e64d9e6bd7b6973632ea258c7e04937ed727d9630c7fdaac1ee7d02a",
            2,
            "48d0dcb1dc58f9320eaa31383b66e721a3c58e18229f59118d65f90a01aaf3b0",
            3,
            "b17d1c14fc839f497baa0307367b6ac6dcc4b7a6b3c93c0776e423c32238b7a7");
    assertThat(versions).containsKey(FormWords.VERSION);
    for (var version : versions.entrySet()) {
      var file =
          Path.of(
              "../transfers/src/main/resources/com/filesacross/transfers/requests/"
                  + "form-words-%s.properties".formatted(version.getKey()));
      assertThat(sha256(Files.readAllBytes(file)))
          .as("Another word needs another version, with a file of its own, and a line here")
          .isEqualTo(version.getValue());
    }
  }

  // PARTLY_CLOSED

  @Test
  void onlyTheRequestsThatWaitMove() {
    move(second, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    sign(drawn()).then().statusCode(204);
    assertThat(statuses()).containsExactly("CLOSED t", "READY_TO_SEND t");
    assertThat(new String(StoredFiles.read(storedName()), UTF_8))
        .contains(both.one().directoryEntry().toString())
        .doesNotContain(both.other().directoryEntry().toString());
    // Both belong to what was signed.
    openSigned().then().statusCode(200);
  }

  /** The paper would name somebody who isn't asked any more. */
  @Test
  void aRequestThatIsClosedWhileItIsStoredIsNotSigned() {
    var signature = drawn();
    meanwhile(() -> move(second, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF));
    assertRefused(sign(signature), 409, "pack-changed");
    assertThat(signedForms()).isEmpty();
    assertThat(statuses()).containsExactly("CLOSED f", "WAITING_FOR_SIGNATURE f");
  }

  @Test
  void whenAllAreClosedNothingIsSigned() {
    var signature = drawn();
    meanwhile(() -> {
      move(first, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
      move(second, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    });
    assertRefused(sign(signature), 401, "not-signed-in");
    assertThat(signedForms()).isEmpty();
    assertThat(wasSigned()).isFalse();
  }

  // TIMED_OUT

  /** By the time that a form stays without anybody, and by the longest time that one is open. */
  @ParameterizedTest
  @ValueSource(ints = {5, 60})
  void aFormWhoseTimeEndsWhileItIsStoredIsNotSigned(int minutes) {
    if (minutes == 60) {
      for (var count = 0; count < 14; count++) {
        clock.forward(Duration.ofMinutes(4));
        visit(form + "/active", null).then().statusCode(200);
      }
      minutes = 4;
    }
    var signature = drawn();
    var rest = Duration.ofMinutes(minutes);
    meanwhile(() -> clock.forward(rest));
    assertRefused(sign(signature), 401, "not-signed-in");
    assertNothingSigned();
    assertThat(stage()).isEqualTo("TIMED_OUT");
    assertThat(helper.history()).containsExactly("SIGNING_ENDED VISITOR TIMED_OUT");
    assertRefused(sign(signature), 401, "not-signed-in");
    cleanUpLater();
    assertThat(StoredFiles.names()).isEmpty();
  }

  /** The page that loses its connection just then hears the truth, also much later. */
  @Test
  void theLastMomentCounts() {
    var signature = drawn();
    clock.forward(Duration.ofMinutes(5).minusMillis(1));
    sign(signature).then().statusCode(204);
    assertSignedOnce("DRAWN");
  }

  /** "Sign" gives more time, so the seconds that the store needs don't count. */
  @Test
  void aSlowStoreTakesNoTimeFromWhoeverSignsAtTheLastMoment() {
    var signature = drawn();
    clock.forward(Duration.ofMinutes(5).minusSeconds(1));
    use(
        new Store() {
          @Override
          void before() {
            clock.forward(Duration.ofSeconds(8));
            throw down();
          }
        });
    assertRefused(sign(signature), 503, "temporarily-unavailable");
    assertNothingSigned();
    // Whoever hears of that has the whole time again.
    clock.forward(Duration.ofMinutes(5).minusSeconds(9));
    visit(form + "/active", null).then().statusCode(200).body("secondsLeft", equalTo(300));

    clock.forward(Duration.ofMinutes(5).minusSeconds(1));
    meanwhile(() -> clock.forward(Duration.ofSeconds(8)));
    sign(signature).then().statusCode(204);
    assertSignedOnce("DRAWN");
  }

  // Somebody else decides meanwhile

  @Test
  void aPracticeThatIsSuspendedWhileItIsStoredGetsNoSignature() {
    var signature = drawn();
    meanwhile(() -> practices.suspend(both.one()));
    assertRefused(sign(signature), 403, "practice-suspended");
    assertNothingSigned();
  }

  @Test
  void aNewCodeWhileItIsStoredEndsTheForm() {
    var signature = drawn();
    meanwhile(() ->
        postIn(
                session,
                staffPath("/form/code"),
                Map.of("typedBy", staff.email(), "device", "PHONE"))
            .then()
            .statusCode(200));
    assertRefused(sign(signature), 401, "not-signed-in");
    assertNothingSigned();
    assertThat(stage()).isEqualTo("CODE_SHOWN");
  }

  /** Signed and given back at the same moment: whoever comes first. */
  @Test
  void aFormIsEitherSignedOrGivenBack() throws Exception {
    var signature = drawn();
    var answers =
        helper.whileLocked(
            PRACTICE_LOCK,
            () -> sign(signature),
            () -> visit(form + "/return", Map.of("version", 1, "problem", "NAME")));
    var signed = answers.get(0).get().statusCode();
    var returned = answers.get(1).get().statusCode();
    assertThat(List.of(signed, returned)).containsExactlyInAnyOrder(204, 401);
    assertThat(signedForms()).hasSize(signed == 204 ? 1 : 0);
    assertThat(wasSigned()).isEqualTo(signed == 204);
  }

  /** The date of birth was corrected, so whoever holds the tablet must give it again. */
  @Test
  void whoeverHasNotGivenTheDateOfBirthCannotSign() {
    var signature = drawn();
    helper.asAdministrator("UPDATE core.access_grant SET confirmed_at = NULL");
    assertRefused(sign(signature), 403, "not-allowed");
    assertNothingSigned();
  }

  @Test
  void aFormThatThisBrowserDidNotOpenCannotBeSigned() {
    var signature = drawn();
    form = both.other().openForm().toString();
    assertRefused(sign(signature), 404, "not-found");
  }

  // STAFF_OPEN

  @Test
  void theOwnPracticeOpensWhatWasSignedAndThatIsRecorded() {
    assertRefused(openSigned(), 404, "not-found");
    sign(drawn()).then().statusCode(204);
    helper.asAdministrator("TRUNCATE core.history");
    helper.asAdministrator("TRUNCATE transfers.request_opening");

    var answer = openSigned();
    answer.then().statusCode(200);
    assertThat(answer.asByteArray()).isEqualTo(StoredFiles.read(storedName()));
    // It is only ever saved, and never shown at our own address.
    assertThat(answer.getContentType()).isEqualTo("application/octet-stream");
    assertThat(answer.getHeader("Content-Disposition"))
        .isEqualTo("attachment; filename=\"signed-form.html\"");
    assertThat(answer.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
    assertThat(answer.getHeader("Cache-Control")).isEqualTo("no-store");
    assertThat(answer.getHeader("Content-Security-Policy")).startsWith("default-src 'none'");

    assertThat(
            helper.asAdministrator(
                "SELECT concat_ws(' ', type, actor_id, subject_id) FROM core.history"))
        .containsExactly("SIGNED_FORM_OPENED %s %s".formatted(staff.id(), pack));
    assertThat(
            helper.asAdministrator(
                "SELECT request_id || ' ' || opened_by FROM transfers.request_opening"))
        .containsExactlyInAnyOrder(first + " " + staff.id(), second + " " + staff.id());
    openRequest(first).then().body("history[0].event", equalTo("SIGNED_FORM_OPENED"));
  }

  @Test
  void elsewhereItDoesNotExist() {
    sign(drawn()).then().statusCode(204);
    helper.asAdministrator("TRUNCATE core.history");
    var body = Map.of("openedBy", staff.email());
    var other = practices.person(both.other(), "STAFF");
    var theirs = practices.sessionOf(other);
    assertRefused(postIn(theirs, staffPath("/signed-form/open"), body), 404, "not-found");
    // In the own practice, with the pack of the other one.
    assertRefused(
        postIn(
            theirs,
            "/api/staff/practices/%s/signing-packs/%s/signed-form/open"
                .formatted(both.other().id(), pack),
            Map.of("openedBy", other.email())),
        404,
        "not-found");
    // An old tab, in which somebody else signed in meanwhile.
    assertRefused(
        postIn(session, staffPath("/signed-form/open"), Map.of("openedBy", "a@clinic.example")),
        404,
        "not-found");
    assertThat(helper.history()).isEmpty();
  }

  private void openOften(int count) {
    helper.asAdministrator(
        """
        INSERT INTO transfers.request_opening (id, request_id, opened_by, page_id, opened_at,
          practice_id)
        SELECT gen_random_uuid(), '%s', '%s', gen_random_uuid(), '2026-12-24T00:30:00Z', '%s'
        FROM generate_series(1, %d)\
        """
            .formatted(first, staff.id(), both.one().id(), count));
  }

  @Test
  void whoOpenedTooManyWaits() {
    sign(drawn()).then().statusCode(204);
    helper.asAdministrator("INSERT INTO core.setting VALUES ('request-opening.per-day', 200)");
    openOften(199);
    use(
        new Store() {
          @Override
          public Optional<byte[]> read(Place place, UUID name, int most) {
            throw new AssertionError("Nobody needs the file");
          }
        });
    // It counts for both Requests.
    var answer = openSigned();
    assertRefused(answer, 429, "opening-limit");
    assertThat(answer.jsonPath().getString("nextAt")).startsWith("2026-12-25T00:30:00");
  }

  /** Somebody opened others in another tab, while the store was slow. */
  @Test
  void whoReachesTheLimitWhileTheFileIsReadGetsNothing() {
    sign(drawn()).then().statusCode(204);
    helper.asAdministrator("TRUNCATE core.history");
    helper.asAdministrator("INSERT INTO core.setting VALUES ('request-opening.per-day', 200)");
    use(
        new Store() {
          @Override
          public Optional<byte[]> read(Place place, UUID name, int most) {
            openOften(199);
            return super.read(place, name, most);
          }
        });
    var answer = openSigned();
    assertRefused(answer, 429, "opening-limit");
    assertThat(answer.jsonPath().getMap("")).containsKey("nextAt");
    assertThat(helper.history()).isEmpty();
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM transfers.request_opening WHERE opened_by = '%s'"
                    .formatted(staff.id())))
        .containsExactly("199");
  }

  @Test
  void whileTheStoreIsDownNothingIsOpenedAndNothingRecorded() {
    sign(drawn()).then().statusCode(204);
    helper.asAdministrator("TRUNCATE core.history");
    use(
        new Store() {
          @Override
          public Optional<byte[]> read(Place place, UUID name, int most) {
            throw down();
          }
        });
    assertRefused(openSigned(), 503, "temporarily-unavailable");
    assertThat(helper.history()).isEmpty();
    assertThat(helper.asAdministrator("SELECT changed_at FROM core.stored_file"))
        .containsOnlyNulls();
  }

  /** The gate had let them in, and the store was slow. */
  @Test
  void whoIsRemovedWhileTheFileIsReadGetsNothing() {
    sign(drawn()).then().statusCode(204);
    helper.asAdministrator("TRUNCATE core.history");
    use(
        new Store() {
          @Override
          public Optional<byte[]> read(Place place, UUID name, int most) {
            helper.asAdministrator(
                """
                WITH gone AS (UPDATE core.person SET removed_at = now() WHERE id = '%s')
                DELETE FROM core.session\
                """
                    .formatted(staff.id()));
            return super.read(place, name, most);
          }
        });
    assertRefused(openSigned(), 401, "not-signed-in");
    assertThat(helper.history()).isEmpty();
  }

  // FILE_CHANGED

  enum Change {
    OTHER_BYTE,
    LONGER,
    SHORTER,
    EMPTY,
    MISSING
  }

  @ParameterizedTest
  @EnumSource(Change.class)
  void aFileThatIsNotWhatWasSignedIsNotShown(Change change) {
    helper.finishSetUp(helper.newLink());
    sign(drawn()).then().statusCode(204);
    helper.asAdministrator("TRUNCATE core.history");
    var name = storedName();
    var right = StoredFiles.read(name);
    damage(name, right, change);

    assertRefused(openSigned(), 409, "signed-form-changed");
    // Pressed again and again: told and recorded once.
    assertRefused(openSigned(), 409, "signed-form-changed");
    assertThat(helper.history()).containsExactly("SIGNED_FORM_CHANGED PERSON");
    assertThat(emailsAboutFiles()).containsExactly("FILE_CHANGED WAITING");
    emails.sendDue();
    var file = helper.asAdministrator("SELECT id FROM core.stored_file").getFirst();
    assertThat(SentEmails.all())
        .filteredOn(email -> email.text().contains(file))
        .hasSize(1)
        .allSatisfy(email -> {
          assertThat(email.to()).isEqualTo(SignInHelper.EMAIL);
          assertThat(email.text())
              .doesNotContain("Zo", EMAIL, pack, name, first, both.one().name());
        });
    // The Requests stay as they are, because somebody can put the right file back.
    openRequest(first)
        .then()
        .body("status", equalTo("READY_TO_SEND"))
        .body("history[0].event", equalTo("SIGNED_FORM_CHANGED"))
        .body("history[0].method", nullValue());

    StoredFiles.put(name, right);
    // The store is asked again only a minute after the last time.
    assertRefused(openSigned(), 409, "signed-form-changed");
    clock.forward(Duration.ofMinutes(1));
    assertThat(openSigned().asByteArray()).isEqualTo(right);
    // From then on it is news again.
    damage(name, right, change);
    assertRefused(openSigned(), 409, "signed-form-changed");
    assertThat(emailsAboutFiles()).containsExactly("FILE_CHANGED WAITING");
  }

  private static void damage(String name, byte[] right, Change change) {
    var other = right.clone();
    other[right.length / 2] ^= 1;
    switch (change) {
      case OTHER_BYTE -> StoredFiles.put(name, other);
      case LONGER -> StoredFiles.put(name, Arrays.copyOf(right, right.length + 1));
      case SHORTER -> StoredFiles.put(name, Arrays.copyOf(right, right.length - 1));
      case EMPTY -> StoredFiles.put(name, new byte[0]);
      case MISSING -> StoredFiles.remove(name);
    }
  }

  private List<String> emailsAboutFiles() {
    return helper.asAdministrator(
        "SELECT template || ' ' || state FROM core.email WHERE file_id IS NOT NULL");
  }

  /** Two people press at the same moment. */
  @Test
  void aChangedFileIsNewsOnlyOnce() throws Exception {
    sign(drawn()).then().statusCode(204);
    helper.asAdministrator("TRUNCATE core.history");
    StoredFiles.remove(storedName());
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.stored_file FOR UPDATE", this::openSigned, this::openSigned);
    for (var answer : answers) {
      assertRefused(answer.get(), 409, "signed-form-changed");
    }
    assertThat(helper.history()).containsExactly("SIGNED_FORM_CHANGED PERSON");
    assertThat(emailsAboutFiles()).hasSize(1);
  }

  /** How often the store was asked. */
  private AtomicInteger countReads() {
    var reads = new AtomicInteger();
    use(
        new Store() {
          @Override
          public Optional<byte[]> read(Place place, UUID name, int most) {
            reads.incrementAndGet();
            return super.read(place, name, most);
          }
        });
    return reads;
  }

  /** The store has few places, and all practices need them. */
  @Test
  void theStoreIsAskedForAChangedFileOnlyOnceAMinute() throws Exception {
    sign(drawn()).then().statusCode(204);
    StoredFiles.remove(storedName());
    var reads = countReads();
    for (var count = 0; count < 5; count++) {
      assertRefused(openSigned(), 409, "signed-form-changed");
    }
    assertThat(reads).hasValue(1);
    clock.forward(Duration.ofSeconds(59));
    assertRefused(openSigned(), 409, "signed-form-changed");
    assertThat(reads).hasValue(1);

    clock.forward(Duration.ofSeconds(1));
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.stored_file FOR UPDATE", this::openSigned, this::openSigned);
    for (var answer : answers) {
      assertRefused(answer.get(), 409, "signed-form-changed");
    }
    assertThat(reads).hasValue(2);
    assertThat(emailsAboutFiles()).containsExactly("FILE_CHANGED WAITING");
  }

  @Test
  void theStoreIsAskedEachTimeForAFileThatFits() {
    sign(drawn()).then().statusCode(204);
    var reads = countReads();
    openSigned().then().statusCode(200);
    openSigned().then().statusCode(200);
    assertThat(reads).hasValue(2);
  }

  /** It is the only thing that tells anybody. */
  @Test
  void anEmailAboutAChangedFileThatNeverLeftIsQueuedAgain() throws Exception {
    sign(drawn()).then().statusCode(204);
    helper.asAdministrator("TRUNCATE core.history");
    StoredFiles.remove(storedName());
    assertRefused(openSigned(), 409, "signed-form-changed");
    for (var lost :
        List.of(
            "DELETE FROM core.email WHERE file_id IS NOT NULL",
            """
            UPDATE core.email SET state = 'FAILED', subject = NULL, body = NULL
            WHERE file_id IS NOT NULL\
            """)) {
      helper.asAdministrator(lost);
      clock.forward(Duration.ofMinutes(1));
      assertRefused(openSigned(), 409, "signed-form-changed");
      assertThat(emailsAboutFiles()).containsExactly("FILE_CHANGED WAITING");
    }
    // One that was sent is enough, whatever became of it.
    helper.asAdministrator(
        """
        UPDATE core.email SET state = 'SENT', message_id = 'invented', subject = NULL, body = NULL
        WHERE file_id IS NOT NULL\
        """);
    clock.forward(Duration.ofMinutes(1));
    assertRefused(openSigned(), 409, "signed-form-changed");
    assertThat(emailsAboutFiles()).containsExactly("FILE_CHANGED SENT");
    // The practice has seen it once, and not once for each email.
    assertThat(helper.history()).containsExactly("SIGNED_FORM_CHANGED PERSON");
  }

  @Test
  void aChangedFileIsOneLineInTheLogWithoutDetails() {
    sign(drawn()).then().statusCode(204);
    StoredFiles.remove(storedName());
    var lines = new ArrayList<String>();
    var recorder =
        new Handler() {
          @Override
          public void publish(LogRecord line) {
            if (line.getLoggerName().endsWith(".FileVault")) {
              lines.add(line.getLevel() + " " + line.getMessage());
            }
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };
    Logger.getLogger("").addHandler(recorder);
    try {
      assertRefused(openSigned(), 409, "signed-form-changed");
      clock.forward(Duration.ofMinutes(1));
      assertRefused(openSigned(), 409, "signed-form-changed");
    } finally {
      Logger.getLogger("").removeHandler(recorder);
    }
    assertThat(lines).containsExactly("ERROR A stored file isn't what it was");
  }
}
