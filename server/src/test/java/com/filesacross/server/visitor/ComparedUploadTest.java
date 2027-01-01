package com.filesacross.server.visitor;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.TestSender.files;
import static com.filesacross.server.testing.TestSender.leaveOut;
import static com.filesacross.server.testing.TestSender.send;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;

import com.filesacross.core.files.CheckWork;
import com.filesacross.core.files.Compared;
import com.filesacross.core.files.FileCheck.Answer;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.Wanted;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Asked;
import com.filesacross.server.testing.OpenedRequests.How;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestChecks;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestSender;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.DeliveryWork;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What follows from comparing a file with the Patient of its Request (Story 4.4, FR-17). */
@ServerTest
class ComparedUploadTest {

  private static final Asked CLINIC =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000da"),
          "Lower Street Clinic",
          "Parkes",
          "0255501212",
          "7KQ-4TY");

  /** The name of somebody else's file can be their name. */
  private static final String NAME = remember("Marigold Thistlewood invented.xml");

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TestChecks checks;
  @Inject TestSender sender;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject CheckWork work;
  @Inject DeliveryWork deliveries;

  private Practice practice;
  private Opened opened;

  @BeforeEach
  void anOpenedRequest() {
    begin(How.DRAWN);
  }

  private void begin(How how) {
    helper.startEmpty();
    practice = practices.add().one();
    practices.nothingIsSigned();
    opened = requests.open(practice, how, List.of(CLINIC)).getFirst();
    helper.asAdministrator("TRUNCATE core.history, core.email");
    sender.clear();
  }

  @AfterEach
  void nothingPrivateIsInTheHistoryOrAnEmail() {
    clock.runNormally();
    var left = new ArrayList<>(helper.asAdministrator("SELECT h::text FROM core.history h"));
    left.addAll(helper.asAdministrator("SELECT e::text FROM core.email e"));
    assertThat(String.join("\n", left)).doesNotContain("Marigold", "invented.xml");
    // The year of birth. An ID or something encrypted can have the same four signs by chance.
    assertThat(String.join("\n", left).replaceAll("[0-9a-f]{8}-[0-9a-f-]{27}", ""))
        .doesNotContainPattern("\\b1961\\b");
    sender.clear();
  }

  private List<String> history() {
    return helper.asAdministrator(
        "SELECT type || ' ' || details FROM core.history WHERE type LIKE 'FILES%' ORDER BY id");
  }

  private JsonPath staffPage() {
    var staff = practices.person(practice, "STAFF");
    var answer =
        postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/requests/%s/open".formatted(practice.id(), opened.request()),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    assertThat(answer.asString()).doesNotContain("Marigold");
    return answer.jsonPath();
  }

  /** What Staff read before they look into it: how many, and why. */
  private List<String> perhapsWrong() {
    return staffPage().<Map<String, Object>>getList("perhapsWrong").stream()
        .map(one -> one.get("why") + " " + one.get("count"))
        .toList();
  }

  private String refused(RefusedWhy why) {
    var file = sender.upload(opened, NAME);
    sender.check(file, new Answer.Refused(why, null));
    return file;
  }

  /** K4: a parent who signs for a child says nothing about whose file it is. */
  @ParameterizedTest
  @EnumSource(
      value = How.class,
      names = {"DRAWN", "PARENT"})
  void theProgramIsAskedAboutThePatient(How how) {
    begin(how);
    sender.scan(sender.upload(opened, "a.xml"));
    work.runDue();
    assertThat(checks.asked().getLast().wanted())
        .isEqualTo(
            new Wanted(
                OpenedRequests.PATIENT, OpenedRequests.PREVIOUS_NAME, LocalDate.of(1961, 4, 23)));
  }

  @ParameterizedTest
  @EnumSource(Compared.class)
  void thePageSaysWhatCameOfIt(Compared compared) {
    var file = sender.upload(opened, "a.pdf");
    assertThat(files(opened).getString("files[0].compared")).isNull();
    sender.check(file, compared);
    var isRight = compared == Compared.MATCHED;
    var shown = files(opened);
    assertThat(shown.getString("files[0].compared")).isEqualTo(compared.name());
    assertThat(shown.getString("files[0].state")).isEqualTo(isRight ? "PASSED" : "QUESTION");
    assertThat(shown.getList("refused")).isEmpty();
    // Staff hear nothing of it, and nobody gets an email.
    assertThat(history()).isEmpty();
    assertThat(perhapsWrong()).isEmpty();
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.email")).containsExactly("0");

    var answer = send(opened, file);
    if (isRight) {
      answer.then().statusCode(200);
    } else {
      answer.then().statusCode(409).body("code", equalTo("files-waiting"));
      assertThat(helper.asAdministrator("SELECT state FROM transfers.delivery"))
          .containsExactly("DRAFT");
      // Without it, the others can go.
      var good = sender.upload(opened, "b.pdf");
      opened.post("/files/" + file + "/remove", null).then().statusCode(204);
      send(opened, good).then().statusCode(200);
    }
  }

  /** Whoever presses "Send records" before the result is there isn't kept waiting. */
  @Test
  void aResultCanComeAfterTheFilesAreSent() {
    var file = sender.upload(opened, "a.pdf");
    send(opened, file).then().statusCode(200);
    sender.check(file, Compared.NOT_READABLE);
    assertThat(files(opened).getList("files.state")).containsExactly("QUESTION");
    assertThat(files(opened).getString("sent.kind")).isEqualTo("FULL");
  }

  /**
   * Send and the result of a check that has looked into the file already, which both wait for it.
   *
   * @return what Send says
   */
  private Response sendBeside(String file, Answer result, boolean isResultFirst) throws Exception {
    sender.scan(file);
    var isLooking = new CountDownLatch(1);
    var canAnswer = new CountDownLatch(1);
    checks.answer(_ -> {
      isLooking.countDown();
      try {
        canAnswer.await(20, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
      return result;
    });
    try (var other = Executors.newVirtualThreadPerTaskExecutor()) {
      var check = other.submit(() -> work.runDue());
      assertThat(isLooking.await(20, TimeUnit.SECONDS)).isTrue();
      Callable<Response> sending = () -> send(opened, file);
      Callable<Response> answering =
          () -> {
            canAnswer.countDown();
            check.get();
            return null;
          };
      var answers =
          helper.whileAllWait(
              "SELECT 1 FROM core.incoming_file WHERE id = '%s' FOR UPDATE".formatted(file),
              isResultFirst ? List.of(answering, sending) : List.of(sending, answering),
              () -> {});
      answers.get(isResultFirst ? 0 : 1).get();
      return answers.get(isResultFirst ? 1 : 0).get();
    }
  }

  /** Either Send sees what the check says, or that finds what was sent. In both orders. */
  @Test
  void aQuestionJustBeforeSendStopsIt() throws Exception {
    var file = sender.upload(opened, "a.pdf");
    sendBeside(file, new Answer.Passed(Compared.NOT_FOUND), true)
        .then()
        .statusCode(409)
        .body("code", equalTo("files-waiting"));
    assertThat(files(opened).getList("files.state")).containsExactly("QUESTION");
    assertThat(files(opened).getBoolean("open")).isTrue();
  }

  @Test
  void aQuestionJustAfterSendFindsItSent() throws Exception {
    var file = sender.upload(opened, "a.pdf");
    sendBeside(file, new Answer.Passed(Compared.NOT_FOUND), false)
        .then()
        .statusCode(200)
        .body("files.state", equalTo(List.of("CHECKING")));
    assertThat(files(opened).getList("files.state")).containsExactly("QUESTION");
    assertThat(files(opened).getBoolean("open")).isFalse();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aFileOfSomebodyElseAtTheMomentOfSendIsWrittenDownOnce(boolean isResultFirst)
      throws Exception {
    var file = sender.upload(opened, NAME);
    sendBeside(file, new Answer.Refused(RefusedWhy.OTHER_PERSON, null), isResultFirst)
        .then()
        .statusCode(isResultFirst ? 409 : 200);
    deliveries.runDue();
    assertThat(files(opened).getList("files")).isEmpty();
    assertThat(files(opened).getList("refused.why")).containsExactly("OTHER_PERSON");
    assertThat(history()).filteredOn(line -> line.startsWith("FILES_REFUSED")).hasSize(1);
    assertThat(perhapsWrong()).containsExactly("OTHER_PERSON 1");
  }

  // OTHER and SEVERAL

  @ParameterizedTest
  @EnumSource(
      value = RefusedWhy.class,
      names = {"OTHER_PERSON", "SEVERAL_PEOPLE"})
  void aFileOfSomebodyElseGoesAndStaffHearOfIt(RefusedWhy why) {
    var good = sender.upload(opened, "a.pdf");
    var bad = refused(why);
    var shown = files(opened);
    assertThat(shown.getList("refused.why")).containsExactly(why.name());
    assertThat(shown.getString("refused[0].inner")).isNull();
    assertThat(shown.getList("files.id")).containsExactly(good);
    send(opened, good).then().statusCode(409).body("code", equalTo("files-refused"));
    // Also before anything is sent: perhaps the Request is wrong, and only Staff can know.
    assertThat(perhapsWrong()).containsExactly(why + " 1");
    assertThat(history())
        .containsExactly("FILES_REFUSED {\"FILES\": 1, \"REASON\": \"%s\"}".formatted(why));
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.email")).containsExactly("0");

    leaveOut(opened, bad).then().statusCode(200);
    assertThat(perhapsWrong()).isEmpty();
    assertThat(files(opened).getString("refused[0].name")).isEqualTo(NAME);
    send(opened, good).then().statusCode(200);
    // What was written down before isn't written down a second time.
    deliveries.runDue();
    assertThat(history()).filteredOn(line -> line.startsWith("FILES_REFUSED")).hasSize(1);
    // The Record is incomplete without it, and nobody needs its name for that.
    assertThat(history()).contains("FILES_LEFT_OUT {\"FILES\": 1}");
    for (var isCancelled : List.of(false, true)) {
      if (isCancelled) {
        opened
            .post("/files/cancel", Map.of("sentAt", files(opened).getString("sent.at")))
            .then()
            .statusCode(200);
      }
      shown = files(opened);
      assertThat(shown.getList("refused.id")).containsExactly(bad);
      assertThat(shown.getString("refused[0].name")).isNull();
      assertThat(shown.getBoolean("refused[0].leftOut")).isTrue();
      assertThat(helper.asAdministrator("SELECT count(name) FROM core.refused_file"))
          .containsExactly("0");
    }
  }

  /** Each reason is something else to do, and one of them can be there several times. */
  @Test
  void staffReadHowManyThereAreOfEachReason() {
    sender.upload(opened, "a.pdf");
    refused(RefusedWhy.SEVERAL_PEOPLE);
    refused(RefusedWhy.OTHER_PERSON);
    refused(RefusedWhy.OTHER_PERSON);
    refused(RefusedWhy.PASSWORD);
    assertThat(perhapsWrong()).containsExactly("OTHER_PERSON 2", "SEVERAL_PEOPLE 1");
  }

  /** What was refused for another reason, and written down, says nothing about the Request. */
  @Test
  void anEarlierRefusalForAnotherReasonHidesNothing() {
    var file = sender.upload(opened, "a.pdf");
    send(opened, file).then().statusCode(200);
    sender.check(file, new Answer.Refused(RefusedWhy.PASSWORD, null));
    deliveries.runDue();
    assertThat(files(opened).getBoolean("open")).isTrue();
    refused(RefusedWhy.OTHER_PERSON);
    assertThat(history())
        .filteredOn(line -> line.startsWith("FILES_REFUSED"))
        .containsExactly(
            "FILES_REFUSED {\"FILES\": 1, \"REASON\": \"PASSWORD\"}",
            "FILES_REFUSED {\"FILES\": 1, \"REASON\": \"OTHER_PERSON\"}");
  }

  /** Only these two can name the person by the name of their file. */
  @Test
  void theDatabaseKeepsTheNamesOfAllOthers() {
    refused(RefusedWhy.PASSWORD);
    assertThatThrownBy(() -> helper.asAdministrator("UPDATE core.refused_file SET name = NULL"))
        .hasMessageContaining("refused_file_named_check");
  }

  /** No other reason is the business of Staff before anything is sent. */
  @ParameterizedTest
  @EnumSource(
      value = RefusedWhy.class,
      mode = EnumSource.Mode.EXCLUDE,
      names = {"VIRUS", "OTHER_PERSON", "SEVERAL_PEOPLE"})
  void whatIsWrongWithTheFileItselfStaysWithItsSender(RefusedWhy why) {
    refused(why);
    assertThat(history()).isEmpty();
    assertThat(perhapsWrong()).isEmpty();
  }

  /** SAME_AGAIN: trying once more is no way round, and doesn't fill the History. */
  @Test
  void theSameFileIsRefusedAgain() {
    var first = refused(RefusedWhy.OTHER_PERSON);
    var second = sender.upload(opened, NAME, first);
    sender.check(second, new Answer.Refused(RefusedWhy.SEVERAL_PEOPLE, null));
    assertThat(files(opened).getList("refused.id")).containsExactly(first, second);
    assertThat(history()).hasSize(1);
    assertThat(perhapsWrong()).containsExactly("OTHER_PERSON 1", "SEVERAL_PEOPLE 1");
    clock.forward(Duration.ofHours(24));
    requests.enter(opened);
    refused(RefusedWhy.OTHER_PERSON);
    assertThat(history()).hasSize(2);
  }

  @Test
  void theRightFileInItsPlaceEndsIt() {
    var bad = refused(RefusedWhy.OTHER_PERSON);
    var good = sender.upload(opened, "a.pdf", bad);
    assertThat(files(opened).getList("refused")).isEmpty();
    assertThat(perhapsWrong()).isEmpty();
    sender.check(good, Compared.MATCHED);
    send(opened, good).then().statusCode(200);
  }

  /** Nobody can turn a refused one into a file of the Record, whatever they ask for. */
  @Test
  void nothingBringsARefusedFileBack() {
    var good = sender.upload(opened, "a.pdf");
    var bad = refused(RefusedWhy.OTHER_PERSON);
    opened.post("/files/" + bad + "/finish", null).then().statusCode(404);
    opened.post("/files/" + bad + "/remove", null).then().statusCode(204);
    opened.post("/files/" + bad + "/continue", Map.of("parts", List.of())).then().statusCode(404);
    assertThat(files(opened).getList("files.id")).containsExactly(good);
    for (var files : List.of(List.of(good), List.of(good, bad))) {
      send(opened, files.toArray(String[]::new))
          .then()
          .statusCode(409)
          .body("code", equalTo("files-refused"));
    }
    leaveOut(opened, bad).then().statusCode(200);
    send(opened, good, bad).then().statusCode(409).body("code", equalTo("files-changed"));
    assertThat(
            helper.asAdministrator(
                "SELECT state FROM core.incoming_file WHERE id = '%s'".formatted(bad)))
        .containsExactly("REMOVING");
    assertThat(files(opened).getList("refused.id")).containsExactly(bad);
  }

  /** After Send it is a refusal as every other one, and Staff hear why. */
  @Test
  void afterSendStaffHearOfItToo() {
    var good = sender.upload(opened, "a.pdf");
    var bad = sender.upload(opened, NAME);
    send(opened, good, bad).then().statusCode(200);
    sender.check(bad, new Answer.Refused(RefusedWhy.OTHER_PERSON, null));
    assertThat(perhapsWrong()).containsExactly("OTHER_PERSON 1");
    deliveries.runDue();
    deliveries.runDue();
    assertThat(history())
        .containsExactly("FILES_REFUSED {\"FILES\": 1, \"REASON\": \"OTHER_PERSON\"}");
    leaveOut(opened, bad).then().statusCode(200).body("refused", hasSize(1));
    assertThat(helper.asAdministrator("SELECT count(name) FROM core.refused_file"))
        .containsExactly("0");
    assertThat(perhapsWrong()).isEmpty();
  }

  /** ENDS_MEANWHILE: whoever removes it during the check hears nothing more of it. */
  @Test
  void aFileThatIsRemovedDuringTheCheckStaysSo() {
    var file = sender.upload(opened, NAME);
    sender.scan(file);
    checks.answer(_ -> {
      opened.post("/files/" + file + "/remove", null).then().statusCode(204);
      return new Answer.Refused(RefusedWhy.OTHER_PERSON, null);
    });
    work.runDue();
    assertThat(files(opened).getList("refused")).isEmpty();
    assertThat(history()).isEmpty();
    assertThat(perhapsWrong()).isEmpty();
  }
}
