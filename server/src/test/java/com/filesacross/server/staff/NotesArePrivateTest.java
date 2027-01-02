package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.callHelping;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.outside.OutsideWork;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Asked;
import com.filesacross.server.testing.OpenedRequests.How;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.OutsideFiles;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * OTHERS of Story 5.5: nobody outside the practice gets a note, or any sign that there is one. So
 * each of them gets the same answers, byte for byte, with a note and without.
 */
@ServerTest
class NotesArePrivateTest {

  private static final Asked CLINIC =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000ab"),
          "Private Street Clinic",
          "Dubbo",
          "0255501011",
          "7KQ-4TW");

  private static final String TEXT = remember("Marked-Note-Quokka-5519");
  private static final String GONE = remember("Marked-Note-Numbat-5520");

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject EmailWorker emails;
  @Inject Transactions transactions;
  @Inject OutsideWork outside;

  private Both both;
  private Opened opened;
  private Person staff;
  private Person admin;
  private Person stranger;
  private String ofStranger;
  private String superAdmin;
  private String help;

  @BeforeEach
  void aRequestThatAnOldPracticeOpened() {
    helper.startEmpty();
    var account = helper.account();
    both = practices.add();
    practices.nothingIsSigned();
    helper.asAdministrator("DELETE FROM core.email");
    opened = requests.open(both.one(), How.DRAWN, List.of(CLINIC)).getFirst();
    staff = practices.person(both.one(), "STAFF");
    admin = practices.person(both.one(), "PRACTICE_ADMIN");
    stranger = practices.person(both.other(), "PRACTICE_ADMIN");
    ofStranger = practices.sessionOf(stranger);
    // Each practice has an invented one that waits.
    helper.asAdministrator("TRUNCATE core.outside_entry");
    superAdmin = helper.signedIn(account);
    help = SignInHelper.startHelping(superAdmin, both.one().id());
    emails.sendDue();
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private String own(String what) {
    return "/api/staff/practices/%s/%s".formatted(both.one().id(), what);
  }

  private String notes() {
    return own("requests/%s/notes".formatted(opened.request()));
  }

  private String addOne(String text) {
    return addTo(opened.request(), text);
  }

  private String addTo(String request, String text) {
    var press = UUID.randomUUID();
    postIn(
            practices.sessionOf(staff),
            own("requests/%s/notes".formatted(request)),
            Map.of("pressedBy", staff.email(), "text", text, "press", press))
        .then()
        .statusCode(204);
    return helper
        .asAdministrator(
            "SELECT id FROM transfers.request_note WHERE press = '%s'".formatted(press))
        .getFirst();
  }

  /** One that stays, and one that was deleted. */
  private String addNotes() {
    var gone = addOne(GONE);
    postIn(
            practices.sessionOf(admin),
            notes() + "/" + gone + "/delete",
            Map.of("pressedBy", admin.email()))
        .then()
        .statusCode(204);
    return addOne(TEXT);
  }

  /** Status, headers and body. */
  private static String whole(Response answer) {
    // Each one, also when a name comes twice.
    var headers =
        answer.getHeaders().asList().stream()
            .filter(one -> !one.getName().equalsIgnoreCase("date"))
            .map(one -> one.getName().toLowerCase(Locale.ROOT) + ": " + one.getValue())
            .sorted()
            .toList();
    return answer.statusCode()
        + " "
        + headers
        + " "
        + new String(answer.asByteArray(), java.nio.charset.StandardCharsets.ISO_8859_1);
  }

  private Response asHelper(String method, String path, Object body) {
    return callHelping(superAdmin, help, method, path, body);
  }

  /** What everybody else can ask, by its name. */
  private Map<String, String> answersOfOthers() {
    var all = new LinkedHashMap<String, String>();
    // The Old Practice. The steps of the signer are in SigningFormsTest.
    all.put("link", whole(opened.call("GET", "", null)));
    all.put("what was sent", whole(opened.post("/request", null)));
    all.put("signed form", whole(opened.post("/signed-form", null)));
    all.put("form", whole(opened.reopen()));
    // The Super Admin, without and with a practice.
    all.put("practices", whole(getIn(superAdmin, "/api/staff/practices")));
    all.put("people", whole(getIn(superAdmin, own("people"))));
    for (var what : List.of("details", "details/history", "team", "team/history", "settings")) {
      all.put("helping " + what, whole(asHelper("GET", own(what), null)));
    }
    for (var what : List.of("requests/open", "requests/open/mark")) {
      all.put("helping " + what, whole(asHelper("GET", own(what), null)));
      all.put("super " + what, whole(getIn(superAdmin, own(what))));
      all.put("stranger " + what, whole(getIn(ofStranger, own(what))));
    }
    all.put("support problems", whole(getIn(superAdmin, "/api/staff/support/problems")));
    all.put(
        "support search",
        whole(
            postIn(superAdmin, "/api/staff/support/search", Map.of("practice", both.one().id()))));
    var page = new HashMap<String, Object>();
    page.put("page", UUID.fromString("0197e000-0000-7000-8000-0000000000ac"));
    page.put("openedBy", stranger.email());
    var open = own("requests/%s/open".formatted(opened.request()));
    all.put("stranger open", whole(postIn(ofStranger, open, page)));
    page.put("openedBy", SignInHelper.EMAIL);
    all.put("super open", whole(postIn(superAdmin, open, page)));
    all.put("helping open", whole(asHelper("POST", open, page)));
    // Another practice sees its own ones.
    var others = "/api/staff/practices/%s/requests/".formatted(both.other().id());
    var search = Map.of("text", TEXT, "statuses", List.of());
    all.put("stranger search", whole(postIn(ofStranger, own("requests/search"), search)));
    all.put("super search", whole(postIn(superAdmin, own("requests/search"), search)));
    all.put("helping search", whole(asHelper("POST", own("requests/search"), search)));
    all.put("own search", whole(postIn(ofStranger, others + "search", search)));
    all.put("own list", whole(postIn(ofStranger, others + "list", Map.of("list", "OPEN"))));
    all.put("own mark", whole(getIn(ofStranger, others + "open/mark")));
    return all;
  }

  /**
   * What the Super Admin sees of the Request, but not the moment. It is asked by itself, because
   * some of the answers above are entries of its own in the History. Even the deletion of a note is
   * none.
   */
  private String openedForSupport() {
    var path = "/api/staff/support/requests/%s/openings".formatted(opened.request());
    var answer = postIn(superAdmin, path, "");
    answer.then().statusCode(200);
    return answer.asString().replaceAll("\"asOf\":\"[^\"]*\"", "");
  }

  @Test
  void everybodyElseGetsTheSameAnswersWithANoteAndWithout() {
    var without = answersOfOthers();
    assertThat(without.get("what was sent")).startsWith("200 ");
    assertThat(without.get("signed form")).startsWith("200 ").contains("%PDF");
    assertThat(without.get("helping team")).startsWith("200 ");
    assertThat(without.get("own list")).startsWith("200 ");
    assertThat(answersOfOthers()).as("The answers don't change by themselves").isEqualTo(without);
    var support = openedForSupport();
    assertThat(support).contains("LINK_OPENED");
    assertThat(openedForSupport()).isEqualTo(support);
    addNotes();
    assertThat(openedForSupport()).isEqualTo(support);
    assertThat(answersOfOthers()).isEqualTo(without);
  }

  /** Staff wrote it while the form waited, so everything after that could have taken it along. */
  @Test
  void aNoteFromBeforeTheSignatureGoesNowhere() throws Exception {
    helper.startEmpty();
    both = practices.add();
    practices.nothingIsSigned();
    staff = practices.person(both.one(), "STAFF");
    var note = new String[1];
    opened =
        requests
            .open(
                both.one(),
                How.DRAWN,
                List.of(CLINIC),
                () ->
                    note[0] =
                        addTo(
                            helper
                                .asAdministrator(
                                    "SELECT id FROM transfers.request WHERE entry_id = '%s'"
                                        .formatted(CLINIC.entry()))
                                .getFirst(),
                            TEXT))
            .getFirst();
    assertThat(helper.placesOf(TEXT)).containsExactly("transfers.request_note.text");

    var file = opened.post("/signed-form", null);
    assertThat(file.statusCode()).isEqualTo(200);
    try (var pdf = Loader.loadPDF(file.asByteArray())) {
      assertThat(new PDFTextStripper().getText(pdf))
          .contains(CLINIC.name())
          .doesNotContain(TEXT, "Quokka", note[0]);
    }
    for (var answer :
        List.of(
            opened.call("GET", "", null), opened.post("/request", null), opened.reopen(), file)) {
      assertThat(whole(answer)).doesNotContain(TEXT, note[0]);
    }
  }

  /** The answer for a note that is there is the one for a note that never was. */
  @Test
  void nobodyElseCanAddDeleteOrFindOne() {
    var note = addNotes();
    var before = stored();
    var invented = UUID.randomUUID().toString();
    for (var one : List.of(note, invented)) {
      for (var request : List.of(opened.request(), invented)) {
        var path = own("requests/%s/notes".formatted(request));
        for (var email : List.of(stranger.email(), SignInHelper.EMAIL, admin.email())) {
          var add = Map.of("pressedBy", email, "text", "Of others", "press", UUID.randomUUID());
          var earlier = Map.of("page", UUID.randomUUID(), "openedBy", email, "before", one);
          var delete = Map.of("pressedBy", email);
          for (var ask :
              List.of(
                  Map.entry("", add),
                  Map.entry("/earlier", earlier),
                  Map.entry("/" + one + "/delete", delete))) {
            for (var answer :
                List.of(
                    postIn(ofStranger, path + ask.getKey(), ask.getValue()),
                    postIn(superAdmin, path + ask.getKey(), ask.getValue()),
                    asHelper("POST", path + ask.getKey(), ask.getValue()))) {
              assertThat(answer.statusCode()).as(ask.getKey()).isEqualTo(404);
              assertThat(answer.asString())
                  .contains("\"not-found\"")
                  .doesNotContain(TEXT, GONE, note);
            }
          }
        }
      }
    }
    // Through the own practice, with the Request of the other one.
    var through =
        "/api/staff/practices/%s/requests/%s/notes".formatted(both.other().id(), opened.request());
    for (var ask :
        List.of(
            postIn(
                ofStranger,
                through,
                Map.of(
                    "pressedBy",
                    stranger.email(),
                    "text",
                    "Of others",
                    "press",
                    UUID.randomUUID())),
            postIn(
                ofStranger,
                through + "/earlier",
                Map.of("page", UUID.randomUUID(), "openedBy", stranger.email(), "before", note)),
            postIn(
                ofStranger,
                through + "/" + note + "/delete",
                Map.of("pressedBy", stranger.email())))) {
      assertThat(ask.statusCode()).isEqualTo(404);
      assertThat(ask.asString()).contains("\"not-found\"");
    }
    assertThat(stored()).isEqualTo(before);
  }

  private List<String> stored() {
    return helper.asAdministrator(
        """
        SELECT n::text FROM transfers.request_note n
        UNION ALL SELECT d::text FROM transfers.request_note_deletion d
        UNION ALL SELECT h::text FROM core.history h WHERE type LIKE '%NOTE%' ORDER BY 1\
        """);
  }

  /** Nothing is emailed because of a note, and no later email says anything of it. */
  @Test
  void noEmailAndNoFileSaysAnything() {
    var before = helper.asAdministrator("SELECT e::text FROM core.email e ORDER BY id");
    var files = helper.asAdministrator("SELECT f::text FROM core.stored_file f ORDER BY id");
    SentEmails.clear();
    addNotes();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(helper.asAdministrator("SELECT e::text FROM core.email e ORDER BY id"))
        .isEqualTo(before);
    assertThat(helper.asAdministrator("SELECT f::text FROM core.stored_file f ORDER BY id"))
        .isEqualTo(files);

    opened
        .post("/answer", Map.of("kind", "NEEDS_HELP", "press", UUID.randomUUID()))
        .then()
        .statusCode(200);
    emails.sendDue();
    assertThat(SentEmails.all())
        .hasSize(1)
        .allSatisfy(email -> assertThat(email.toString()).doesNotContain(TEXT, GONE, "note"));
    // Only in the table itself: in no History, email or job.
    assertThat(helper.placesOf(TEXT)).containsExactly("transfers.request_note.text");
    assertThat(helper.placesOf(GONE)).isEmpty();
  }

  /**
   * The end of the Request, its email and its entry outside the database are the same with a note
   * and without. Only the deletion of a note has an entry of its own, and it has only an ID.
   */
  @ParameterizedTest
  @ValueSource(strings = {"withdraw", "close"})
  void theEndOfTheRequestSaysNothing(String kind) {
    var without = endOf(kind);
    assertThat(without.getFirst()).contains("7KQ-4TW", "has ended");
    assertThat(OutsideFiles.all()).hasSize(1);
    var entry = OutsideFiles.all().getFirst().split(" ")[4];

    aRequestThatAnOldPracticeOpened();
    var note = addNotes();
    assertThat(endOf(kind)).isEqualTo(without);
    assertThat(helper.placesOf(TEXT)).containsExactly("transfers.request_note.text");
    assertThat(helper.placesOf(GONE)).isEmpty();
    var ofDeletion = OutsideFiles.all().getFirst().split(" ");
    assertThat(OutsideFiles.all())
        .hasSize(2)
        .allSatisfy(line -> assertThat(line).doesNotContain(TEXT, GONE, note));
    assertThat(ofDeletion[4]).isEqualTo("NOTE_DELETED");
    assertThat(OutsideFiles.all().getFirst()).doesNotContain(opened.request());
    assertThat(OutsideFiles.all().getLast())
        .contains(" " + entry + " ", opened.request())
        .doesNotContain(ofDeletion[6]);
  }

  /** The email to the Old Practice, and what its browser gets from then on. */
  private List<String> endOf(String kind) {
    SentEmails.clear();
    var body = new HashMap<String, Object>();
    body.put("status", "OPENED");
    body.put("since", helper.sinceOf(opened.request()));
    body.put("telling", "EMAIL");
    body.put("pressedBy", staff.email());
    if (kind.equals("close")) {
      body.put("choice", "NOT_NEEDED");
    }
    postIn(
            practices.sessionOf(staff),
            own("requests/%s/%s".formatted(opened.request(), kind)),
            body)
        .then()
        .statusCode(204);
    emails.sendDue();
    outside.runDue();
    assertThat(SentEmails.all()).hasSize(1);
    var email = SentEmails.all().getFirst();
    return Stream.of(
            email.subject() + "\n" + email.text(),
            whole(opened.reopen()),
            whole(opened.call("GET", "", null)),
            whole(opened.post("/request", null)),
            whole(opened.post("/signed-form", null)))
        // Random for each Request and each browser.
        .map(one ->
            one.replace(opened.link(), "LINK").replaceAll("__Host-link-browser=[^;]+", "COOKIE"))
        .toList();
  }

  /**
   * Whoever helps the practice can't read it from the database either, nor that one was deleted.
   */
  @Test
  void theHistoryOfTheHelperDoesNotSayIt() {
    addNotes();
    for (var what : List.of("details/history", "team/history")) {
      var answer = asHelper("GET", own(what), null);
      assertThat(answer.statusCode()).isEqualTo(200);
      assertThat(answer.asString()).doesNotContain("NOTE", TEXT, GONE);
    }
    assertThat(getIn(superAdmin, "/api/staff/practice-help/history").asString())
        .doesNotContain("NOTE", TEXT, GONE);

    var inPractice = PracticeScope.of(both.one().id());
    var helping = PracticeScope.helping(both.one().id());
    for (var table :
        List.of(
            "transfers.request_note",
            "transfers.request_note_deletion",
            "core.history WHERE type = 'NOTE_DELETED'")) {
      assertThat(count(inPractice, table)).as("own " + table).isEqualTo(1);
      assertThat(count(helping, table)).as("helping " + table).isZero();
    }
  }

  private int count(PracticeScope scope, String table) {
    return transactions.run(
        scope,
        connection -> {
          try (var question = connection.createStatement();
              var answer = question.executeQuery("SELECT count(*) FROM " + table)) {
            answer.next();
            return answer.getInt(1);
          }
        });
  }
}
