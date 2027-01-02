package com.filesacross.server.visitor;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.history.Actor;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.SignedPapers;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.StoredFiles;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.MissingForSending;
import com.filesacross.transfers.requests.NotReadyToSendException;
import com.filesacross.transfers.requests.PatientContact;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Somebody helps the Patient, or signs for the Patient, and Staff check who that was (Story 2.7).
 */
@ServerTest
class SigningForSomeoneElseTest {

  private static final String NAME = remember("Zoë Invented-Child");
  private static final String EMAIL = remember("zoe.child@patient.example");
  private static final String HELPER = remember("Kim <i>Helper");
  private static final String SIGNER = remember("Kim O'Signer");
  private static final String SIGNER_EMAIL = remember("kim@signer.example");
  private static final String SIGNER_PHONE = remember("0491570157");
  private static final String NUMBER = remember("PA1234567");
  private static final String SEEN = remember("Her licence and the birth certificate. Both fit.");

  private static final List<List<Integer>> LINE = List.of(List.of(100, 200, 400, 100, 700, 300));

  private static final String PRACTICE_LOCK =
      "SELECT 1 FROM core.practice WHERE abn = '%s' FOR UPDATE".formatted(TwoPractices.ABN);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject SignedPapers papers;

  private Both both;
  private Person staff;
  private String session;
  private String pack;
  private UUID request;
  private String form;
  private String visitor;

  @BeforeEach
  void aFormThatIsOpen() {
    helper.startEmpty();
    both = practices.add();
    practices.nothingIsSigned();
    practices.check(both.one(), remember("0255501199"));
    practices.confirmAddress(both.one(), both.one().directoryEntry());
    staff = practices.person(both.one(), "STAFF");
    session = practices.sessionOf(staff);
    pack = both.one().signingPack().toString();
    request = both.one().request();
    changePack("patient_name = '%s', patient_email = '%s'".formatted(NAME, EMAIL));
    visitor = practices.openForm(both.one());
    form = both.one().openForm().toString();
    helper.asAdministrator("TRUNCATE core.history");
  }

  @AfterEach
  void asBefore() {
    clock.runNormally();
  }

  private void changePack(String what) {
    helper.asAdministrator(
        "UPDATE transfers.signing_pack SET %s WHERE id = '%s'".formatted(what, pack));
  }

  private void someoneElseSigns() {
    changePack("someone_else_signs = true");
  }

  private Response look() {
    return Sites.on(VISITOR_HOST)
        .header("Cookie", SignInHelper.VISITOR + "=" + visitor)
        .get("/api/visitor/forms/" + form);
  }

  private Response visit(String path, Object body) {
    return Sites.on(VISITOR_HOST)
        .header("Origin", VISITOR_ORIGIN)
        .header("Cookie", SignInHelper.VISITOR + "=" + visitor)
        .contentType("application/json")
        .body(body)
        .post("/api/visitor/forms/" + form + path);
  }

  private static Map<String, Object> help(String name) {
    return new HashMap<>(Map.of("helper", name));
  }

  private static Map<String, Object> signer(String authority, String words) {
    var signer = new HashMap<String, Object>();
    signer.put("name", " " + SIGNER + "\u200b ");
    signer.put("email", "Kim@Signer.example");
    signer.put("phone", "0491 570 157");
    signer.put("authority", authority);
    signer.put("words", words);
    return signer;
  }

  private static Map<String, Object> parent() {
    return new HashMap<>(Map.of("signer", signer("PARENT", null)));
  }

  /** As the page does it: the text is shown first, and what was typed is sent again with it. */
  private Map<String, Object> readyToSign(Map<String, Object> who, String typedName) {
    var shown = visit("/who", who);
    shown.then().statusCode(200);
    var signature = new HashMap<>(who);
    signature.put("fingerprint", shown.jsonPath().getString("says.fingerprint"));
    signature.put("confirmed", true);
    if (typedName == null) {
      signature.putAll(Map.of("method", "DRAWN", "strokes", LINE));
    } else {
      signature.putAll(Map.of("method", "TYPED", "typedName", typedName, "ticked", true));
    }
    return signature;
  }

  private void signedBySomeoneElse() {
    someoneElseSigns();
    visit("/sign", readyToSign(parent(), null)).then().statusCode(204);
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
    assertThat(answer.asString())
        .doesNotContain("Zo", EMAIL, "Kim", SIGNER_EMAIL, NUMBER, SEEN, "Invented");
  }

  private void assertNothingStored() {
    assertThat(helper.asAdministrator("SELECT pack_id::text FROM transfers.signed_form")).isEmpty();
    assertThat(helper.asAdministrator("SELECT pack_id::text FROM transfers.signer")).isEmpty();
    assertThat(helper.asAdministrator("SELECT id::text FROM core.stored_file")).isEmpty();
    assertThat(helper.history()).isEmpty();
  }

  private String file() {
    var name =
        helper
            .asAdministrator(
                """
                SELECT stored_name FROM core.stored_file f
                JOIN transfers.signed_form s ON s.file_id = f.id\
                """)
            .getFirst();
    return new String(StoredFiles.read(name), UTF_8);
  }

  private Response openRequest() {
    var answer =
        postIn(
            session,
            "/api/staff/practices/%s/requests/%s/open".formatted(both.one().id(), request),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    return answer;
  }

  private Response check(int version, String seen) {
    return check(session, both.one().id(), pack, staff.email(), version, seen);
  }

  private static Response check(
      String session, UUID practice, Object pack, String typedBy, int version, String seen) {
    return postIn(
        session,
        "/api/staff/practices/%s/signing-packs/%s/signer-check".formatted(practice, pack),
        Map.of("typedBy", typedBy, "version", version, "seen", seen));
  }

  private void move(Status to, ClosedReason reason) {
    inPractice(connection -> {
      lifecycle.change(connection, Actor.person(staff.id()), request, to, reason);
      return null;
    });
  }

  private <T> T inPractice(Transactions.Work<T> work) {
    return transactions.run(PracticeScope.of(both.one().id()), work);
  }

  private List<String> checks() {
    return helper.asAdministrator(
        "SELECT concat_ws(' ', version, seen, checked_by, checked_at) FROM transfers.signer_check");
  }

  // HELPED

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aHelperIsRecordedAndThePatientSigns(boolean isTyped) {
    var signature = readyToSign(help("  " + HELPER + " "), isTyped ? "zoe invented child" : null);
    assertNothingStored();
    visit("/sign", signature).then().statusCode(204);

    assertThat(helper.asAdministrator("SELECT helper_name FROM transfers.signed_form"))
        .containsExactly(HELPER);
    assertThat(helper.asAdministrator("SELECT name FROM transfers.signer")).isEmpty();
    assertThat(file())
        .contains(
            "Kim &lt;i&gt;Helper is helping " + NAME,
            NAME + " signs it.",
            "<b>Name</b><br />" + NAME)
        .doesNotContain("Signed by", HELPER);
    openRequest()
        .then()
        .body("signedForm.helper", equalTo(HELPER))
        .body("signedForm.signer", nullValue())
        .body("missing.size()", equalTo(0))
        .body(
            "history.find { it.event == 'SIGNING_FINISHED' }.signedBy",
            equalTo("PATIENT_WITH_HELP"));
    move(Status.SENT, null);
  }

  /** The helper doesn't sign, so the typed name must be the Patient's. */
  @Test
  void aHelperCannotSignInTheOwnName() {
    visit("/sign", readyToSign(help("Kim Helper"), "Kim Helper"))
        .then()
        .statusCode(422)
        .body("wrong", contains("OTHER_NAME"));
    assertNothingStored();
  }

  /** HELPER_EMPTY. */
  @ParameterizedTest
  @CsvSource({"'', HELPER_MISSING", "' \u200b - ', HELPER_MISSING", "LONG, HELPER_TOO_LONG"})
  void aHelperNeedsAName(String typed, String wrong) {
    visit("/who", help(typed.equals("LONG") ? "a".repeat(201) : typed))
        .then()
        .statusCode(422)
        .body("code", equalTo("signer-wrong"))
        .body("wrong", contains(wrong));
    assertNothingStored();
  }

  // SOMEONE_ELSE

  @ParameterizedTest
  @CsvSource({
    "PARENT, , 'as a parent.', Parent",
    "GUARDIAN, , 'as a guardian.', Guardian",
    "ATTORNEY, , 'as an attorney under a power of attorney.', 'Attorney, under a power of attorney'",
    "OTHER, 'Aunt who cares for her', , 'Other, in their own words: Aunt who cares for her'"
  })
  void someoneElseSignsInTheOwnName(String authority, String words, String sentence, String label) {
    someoneElseSigns();
    var who = new HashMap<String, Object>(Map.of("signer", signer(authority, words)));
    var signature = readyToSign(who, "KIM osigner");
    assertNothingStored();
    visit("/sign", signature).then().statusCode(204);

    assertThat(
            helper.asAdministrator(
                """
                SELECT concat_ws('|', name, email, phone, authority, authority_words)
                FROM transfers.signer\
                """))
        .containsExactly(
            String.join("|", SIGNER, SIGNER_EMAIL, SIGNER_PHONE, authority)
                + (words == null ? "" : "|" + words));
    assertThat(file())
        .contains(
            SIGNER
                + " signs this form for "
                + NAME
                + (sentence == null
                    ? ". The details above say as what, in the words of " + SIGNER + "."
                    : ", " + sentence),
            "<dt>Signs as</dt>\n<dd>" + label + "</dd>",
            "<b>Signed by</b><br />" + SIGNER,
            "<b>Signed for</b><br />" + NAME,
            "<b>Date of birth of " + NAME + "</b><br />23 April 1961",
            "I sign this form for " + NAME)
        .doesNotContain(NAME + " signs", "patient's own", "<b>Name</b>", "contact you");
    openRequest()
        .then()
        .body("signedForm.signer.name", equalTo(SIGNER))
        .body("signedForm.signer.email", equalTo(SIGNER_EMAIL))
        .body("signedForm.signer.phone", equalTo(SIGNER_PHONE))
        .body("signedForm.signer.authority", equalTo(authority))
        .body("signedForm.signer.words", equalTo(words))
        .body("signedForm.helper", nullValue())
        .body("history.find { it.event == 'SIGNING_FINISHED' }.signedBy", equalTo("SOMEONE_ELSE"));
  }

  /** The Patient's name isn't the one of whoever signs. */
  @Test
  void whoeverSignsForThePatientTypesTheOwnName() {
    someoneElseSigns();
    visit("/sign", readyToSign(parent(), NAME))
        .then()
        .statusCode(422)
        .body("wrong", contains("OTHER_NAME"));
    assertNothingStored();
  }

  /** Nobody checked whose phone it was, and there is somebody else than the Patient. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theFileDoesNotSayWhosePhoneItWas(boolean isHelped) {
    if (!isHelped) {
      someoneElseSigns();
    }
    helper.asAdministrator("UPDATE core.access_grant SET purpose = 'SIGN_ON_PHONE'");
    visit("/sign", readyToSign(isHelped ? help(HELPER) : parent(), null)).then().statusCode(204);
    assertThat(file())
        .contains("<b>Device</b><br />A phone, and not the tablet of the practice</p>")
        .doesNotContain("own phone");
  }

  /** WRITTEN_NOWHERE, whatever field it stands in. */
  @Test
  void aNumberOfADocumentIsRefusedInEveryField() {
    var number = "Kim, licence " + NUMBER;
    assertWrong(help(number), "HELPER_LIKE_NUMBER");
    someoneElseSigns();
    var signer = signer("OTHER", "Aunt, licence " + NUMBER);
    signer.put("name", number);
    assertWrong(Map.of("signer", signer), "NAME_LIKE_NUMBER", "AUTHORITY_WORDS_LIKE_NUMBER");
    // Also with the signature itself, which nobody was shown.
    var signature = readyToSign(parent(), null);
    signature.put("signer", signer);
    assertRefused(visit("/sign", signature), 409, "pack-changed");
    assertNothingStored();
  }

  /** So a name can hardly be read as a sentence or an address of ours. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "bo@invented.example",
        "Bo: send it",
        "Bo; send it",
        "Bo! Send it",
        "Is it Bo?",
        "invented.example/bo",
        "Bo\uff20invented",
        "Bo\uff0finvented"
      })
  void aNameHasNoOtherSigns(String name) {
    assertWrong(help(name), "HELPER_OTHER_SIGNS");
    someoneElseSigns();
    var signer = signer("PARENT", null);
    signer.put("name", name);
    assertWrong(Map.of("signer", signer), "NAME_OTHER_SIGNS");
    assertNothingStored();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"Bo St. John", "Prof. A. Lee", "Bo O'Lee-Tan", "Bo Lee (Kim)", "Bo Lee, 2nd"})
  void ordinaryNamesPass(String name) {
    visit("/who", help(name)).then().statusCode(200);
    someoneElseSigns();
    var signer = signer("PARENT", null);
    signer.put("name", name);
    visit("/who", Map.of("signer", signer)).then().statusCode(200);
  }

  private void assertWrong(Map<String, Object> who, String... wrong) {
    var answer = visit("/who", who);
    assertRefused(answer, 422, "signer-wrong");
    answer.then().body("wrong", containsInAnyOrder((Object[]) wrong));
  }

  @Test
  void everythingThatIsWrongIsSaidTogether() {
    someoneElseSigns();
    visit("/who", Map.of("signer", Map.of()))
        .then()
        .statusCode(422)
        .body("wrong", containsInAnyOrder("NAME_MISSING", "CONTACT_MISSING", "AUTHORITY_MISSING"));
    visit(
            "/who",
            Map.of(
                "signer",
                Map.of(
                    "name", "a".repeat(201), "email", "kim", "phone", "123", "authority", "OTHER")))
        .then()
        .statusCode(422)
        .body(
            "wrong",
            containsInAnyOrder(
                "NAME_TOO_LONG", "EMAIL_WRONG", "PHONE_WRONG", "AUTHORITY_WORDS_MISSING"));
    visit("/who", Map.of("signer", signer("OTHER", "a".repeat(201))))
        .then()
        .statusCode(422)
        .body("wrong", contains("AUTHORITY_WORDS_TOO_LONG"));
    assertNothingStored();
    // One of the two is enough. Words that belong to nothing are left out.
    var signer = signer("PARENT", "Not asked");
    signer.remove("email");
    visit("/who", Map.of("signer", signer))
        .then()
        .statusCode(200)
        .body("says.who.details.label", contains("Name", "Signs as", "Phone"))
        .body("says.who.text", not(containsString("Not asked")));
  }

  @Test
  void aRequestThatOurPageNeverSendsIsRefused() {
    var bothKinds = parent();
    bothKinds.put("helper", "Kim");
    assertRefused(visit("/who", bothKinds), 400, "bad-request");
    assertRefused(visit("/who", Map.of()), 400, "bad-request");
    bothKinds.putAll(
        Map.of("fingerprint", "a", "confirmed", true, "method", "DRAWN", "strokes", LINE));
    assertRefused(visit("/sign", bothKinds), 400, "bad-request");
  }

  /** The details are needed first, and until then the page only learns for whom it is. */
  @Test
  void theFormIsShownOnceItIsKnownWhoSigns() {
    look()
        .then()
        .body("says.name", equalTo(NAME))
        .body("says.who", nullValue())
        .body("signsFor", nullValue());
    var before = look().jsonPath().getString("basis");
    someoneElseSigns();
    look()
        .then()
        .statusCode(200)
        .body("says", nullValue())
        .body("signsFor.name", equalTo(NAME))
        .body("signsFor.born", equalTo("23 April 1961"))
        .body("signsFor.version", equalTo(1));
    var shown = visit("/who", parent());
    shown.then().body("says.name", equalTo(NAME)).body("signsFor.name", equalTo(NAME));
    // What is typed here is no change by Staff.
    assertThat(shown.jsonPath().getString("basis"))
        .isEqualTo(look().jsonPath().getString("basis"))
        .isEqualTo(before);
    changePack("patient_phone = '0491570006'");
    assertThat(look().jsonPath().getString("basis")).isNotEqualTo(before);
  }

  @Test
  void withoutTheRightDateOfBirthNothingTypedIsRead() {
    someoneElseSigns();
    var signature = readyToSign(parent(), null);
    helper.asAdministrator("UPDATE core.access_grant SET confirmed_at = NULL");
    assertRefused(visit("/who", parent()), 403, "not-allowed");
    assertRefused(visit("/who", Map.of("signer", Map.of())), 403, "not-allowed");
    assertRefused(visit("/sign", signature), 403, "not-allowed");
    look().then().body("signsFor", nullValue()).body("basis", nullValue());
    assertNothingStored();
  }

  // What is signed is what was shown

  @Test
  void otherDetailsThanThoseThatWereShownAreNotSigned() {
    someoneElseSigns();
    for (var change :
        List.of(
            Map.entry("name", "Kim Other"),
            Map.entry("phone", "0491570158"),
            Map.entry("authority", "GUARDIAN"),
            Map.entry("name", ""))) {
      var signature = readyToSign(parent(), null);
      var other = signer("PARENT", null);
      other.put(change.getKey(), change.getValue());
      signature.put("signer", other);
      assertRefused(visit("/sign", signature), 409, "pack-changed");
    }
    var signature = readyToSign(parent(), null);
    signature.remove("signer");
    assertRefused(visit("/sign", signature), 409, "pack-changed");
    assertNothingStored();
  }

  /** The Patient's own form has another text than the one with a helper. */
  @Test
  void aHelperThatWasNotShownIsNotSigned() {
    var signature = readyToSign(help("Kim Helper"), null);
    signature.remove("helper");
    assertRefused(visit("/sign", signature), 409, "pack-changed");
    signature.put("helper", "Kim Other");
    assertRefused(visit("/sign", signature), 409, "pack-changed");
    assertNothingStored();
  }

  @Test
  void whenStaffChangeWhoSignsNeitherCanSign() {
    var patient = readyToSign(help("Kim Helper"), null);
    someoneElseSigns();
    assertRefused(visit("/sign", patient), 409, "pack-changed");
    assertRefused(visit("/who", help("Kim Helper")), 409, "pack-changed");
    var signer = readyToSign(parent(), null);
    changePack("someone_else_signs = false");
    assertRefused(visit("/sign", signer), 409, "pack-changed");
    assertRefused(visit("/who", parent()), 409, "pack-changed");
    assertNothingStored();
  }

  @Test
  void pressedTwiceItIsSignedOnce() throws Exception {
    someoneElseSigns();
    var signature = readyToSign(parent(), null);
    var answers =
        helper.whileLocked(
            PRACTICE_LOCK, () -> visit("/sign", signature), () -> visit("/sign", signature));
    assertThat(List.of(answers.get(0).get().statusCode(), answers.get(1).get().statusCode()))
        .containsExactlyInAnyOrder(204, 401);
    assertThat(helper.asAdministrator("SELECT name FROM transfers.signer")).containsExactly(SIGNER);
  }

  /** The same press as before, however long somebody typed. */
  @Test
  void sayingWhoSignsGivesMoreTime() {
    someoneElseSigns();
    helper.asAdministrator(
        "UPDATE core.visitor_session SET ends_at = started_at + interval '5 minutes'");
    clock.forward(Duration.ofMinutes(4));
    visit("/who", Map.of("signer", Map.of())).then().statusCode(422);
    clock.forward(Duration.ofMinutes(4));
    visit("/who", parent()).then().statusCode(200).body("secondsLeft", equalTo(300));
  }

  // CHILD_FACT and BECOMES_18

  /** In the practice's time zone. In UTC the day before hasn't ended yet. */
  @ParameterizedTest
  @CsvSource({
    "2008-12-24, 2026-12-23T12:59:59Z, true",
    "2008-12-24, 2026-12-23T13:00:00Z, false",
    "2008-02-29, 2026-02-28T12:59:59Z, true",
    "2008-02-29, 2026-02-28T13:00:00Z, false"
  })
  void whereAChildLivesIsSaidUntilTheDayOfTheBirthday(String born, Instant now, boolean isUnder18) {
    clock.stopAt(now);
    changePack("date_of_birth = '%s'".formatted(born));
    visitor = practices.openForm(both.one());
    var know = look().jsonPath().getList("says.know", String.class);
    assertThat(know.getFirst().startsWith(NAME + " is under 18. ")).isEqualTo(isUnder18);
    assertThat(know).filteredOn(text -> text.contains("under 18")).hasSize(isUnder18 ? 1 : 0);
    // Nobody is kept from signing, whatever the age is.
    var signature =
        new HashMap<String, Object>(Map.of("confirmed", true, "method", "DRAWN", "strokes", LINE));
    signature.put("fingerprint", look().jsonPath().getString("says.fingerprint"));
    visit("/sign", signature).then().statusCode(204);
    assertThat(file().contains("is under 18")).isEqualTo(isUnder18);
  }

  /** What was read isn't what would be signed any more. */
  @Test
  void whoeverBecomes18WhileTheFormIsOpenReadsItAgain() {
    clock.stopAt(Instant.parse("2026-12-23T12:59:00Z"));
    changePack("date_of_birth = '2008-12-24'");
    visitor = practices.openForm(both.one());
    var before = look().jsonPath();
    clock.forward(Duration.ofMinutes(2));
    assertRefused(
        visit(
            "/sign",
            Map.of(
                "fingerprint",
                before.getString("says.fingerprint"),
                "confirmed",
                true,
                "method",
                "DRAWN",
                "strokes",
                LINE)),
        409,
        "pack-changed");
    assertThat(look().jsonPath().getString("basis")).isNotEqualTo(before.getString("basis"));
  }

  // NO_CHECK

  @Test
  void withoutTheCheckNothingCanBeSent() {
    signedBySomeoneElse();
    openRequest()
        .then()
        .body("status", equalTo("READY_TO_SEND"))
        .body("signedForm.check", nullValue())
        .body("missing", contains("SIGNER_CHECK"));
    assertThat(missing()).containsExactly(MissingForSending.SIGNER_CHECK);
    assertThatThrownBy(() -> move(Status.SENT, null))
        .isInstanceOfSatisfying(
            NotReadyToSendException.class,
            refused ->
                assertThat(refused.missing()).containsExactly(MissingForSending.SIGNER_CHECK));
    assertThat(
            helper.asAdministrator(
                "SELECT status FROM transfers.request WHERE id = '%s'".formatted(request)))
        .containsExactly("READY_TO_SEND");

    check(0, SEEN).then().statusCode(200);
    assertThat(missing()).isEmpty();
    move(Status.SENT, null);
    openRequest().then().body("status", equalTo("SENT"));
  }

  /**
   * If the row of the signer were ever lost. On paper that can't happen, because the signer is a
   * part of the form there: nothing is sent before the check of whoever signed, and messages go to
   * that person.
   */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whenNothingSaysWhoSignedNothingIsSentAndNobodyGetsAMessage(boolean isOnScreen) {
    if (isOnScreen) {
      signedBySomeoneElse();
      helper.asAdministrator("DELETE FROM transfers.signer");
      openRequest()
          .then()
          .body("missing", contains("SIGNER_CHECK"))
          .body("signedForm.signer", nullValue())
          .body("signedForm.canCheck", equalTo(false));
    } else {
      someoneElseSigns();
      papers.clear();
      papers.sign(papers.desk(both.one(), request, staff));
      openRequest()
          .then()
          .body("missing", contains("SIGNER_CHECK"))
          .body("signedForm", nullValue())
          .body("paperForm.signer.name", equalTo(SignedPapers.SIGNER))
          .body("paperForm.canCheck", equalTo(true));
    }
    assertThat(missing()).containsExactly(MissingForSending.SIGNER_CHECK);
    assertThatThrownBy(() -> move(Status.SENT, null))
        .isInstanceOfSatisfying(
            NotReadyToSendException.class,
            refused ->
                assertThat(refused.missing()).containsExactly(MissingForSending.SIGNER_CHECK));
    if (isOnScreen) {
      assertThatThrownBy(this::contact).isInstanceOf(IllegalStateException.class);
    } else {
      assertThat(contact())
          .isEqualTo(new PatientContact(SignedPapers.SIGNER, SignedPapers.SIGNER_EMAIL, null));
    }
    // That is the check of the form on a screen, and nobody signed there who is known.
    assertRefused(check(0, SEEN), 404, "not-found");
  }

  /** A parent and a child can have the same name, so it is said and not refused. */
  @ParameterizedTest
  @CsvSource({"zoe INVENTED child, true", "Zoë Invented, false"})
  void staffLearnWhenTheSignerHasThePatientsName(String name, boolean isSame) {
    someoneElseSigns();
    var signer = signer("PARENT", null);
    signer.put("name", name);
    visit("/sign", readyToSign(new HashMap<>(Map.of("signer", signer)), null))
        .then()
        .statusCode(204);
    openRequest().then().body("signedForm.signer.isNamedLikePatient", equalTo(isSame));
  }

  private Set<MissingForSending> missing() {
    return openRequest().jsonPath().getList("sending.missing", String.class).stream()
        .filter(what -> !what.equals("PRACTICE_NOT_CHECKED"))
        .map(MissingForSending::valueOf)
        .collect(Collectors.toSet());
  }

  // CHECKED

  @Test
  void theCheckSaysWhoWhenAndWhatWasSeen() {
    signedBySomeoneElse();
    clock.forward(Duration.ofMinutes(3));
    check(0, "  " + SEEN + "\n")
        .then()
        .statusCode(200)
        .body("version", equalTo(1))
        .body("seen", equalTo(SEEN))
        .body("by", equalTo("Invented Person " + staff.id()))
        .body("at", equalTo("2026-12-24T01:03:00Z"));
    openRequest()
        .then()
        .body("signedForm.check.seen", equalTo(SEEN))
        .body("signedForm.check.by", equalTo("Invented Person " + staff.id()))
        .body("missing.size()", equalTo(0))
        .body("history[0].event", equalTo("SIGNER_CHECKED"))
        .body("history[0].name", equalTo("Invented Person " + staff.id()));
    // The History says nothing about what it was.
    assertThat(
            helper.asAdministrator(
                "SELECT details::text || subject_id FROM core.history WHERE type = 'SIGNER_CHECKED'"))
        .containsExactly("{}" + pack);
  }

  @Test
  void aCorrectionReplacesTheWordsAndIsRecorded() {
    signedBySomeoneElse();
    check(0, SEEN).then().statusCode(200);
    // The answer was lost, so the same is sent again.
    check(0, SEEN).then().statusCode(200).body("version", equalTo(1));
    var admin = practices.person(both.one(), "PRACTICE_ADMIN");
    var other = practices.sessionOf(admin);
    clock.forward(Duration.ofMinutes(1));
    check(other, both.one().id(), pack, admin.email(), 1, "Only her licence")
        .then()
        .statusCode(200)
        .body("version", equalTo(2));
    // Whoever still has the page from before doesn't overwrite it.
    assertRefused(check(1, "Something else"), 409, "signer-check-changed");
    assertThat(checks())
        .containsExactly("2 Only her licence %s 2026-12-24 01:01:00+00".formatted(admin.id()));
    assertThat(helper.history().stream().filter(entry -> entry.startsWith("SIGNER_CHECK")))
        .containsExactlyInAnyOrder("SIGNER_CHECKED PERSON", "SIGNER_CHECK_CORRECTED PERSON");
  }

  @Test
  void ofTwoAtTheSameMomentOnlyOneIsRecorded() throws Exception {
    signedBySomeoneElse();
    var answers =
        helper.whileLocked(
            PRACTICE_LOCK, () -> check(0, "Her licence"), () -> check(0, "Her passport"));
    assertThat(List.of(answers.get(0).get().statusCode(), answers.get(1).get().statusCode()))
        .containsExactlyInAnyOrder(200, 409);
    assertThat(checks()).hasSize(1);
  }

  /** What was sent went out because of this check. */
  @Test
  void onceSomethingWasSentTheCheckStays() {
    signedBySomeoneElse();
    openRequest().then().body("signedForm.canCheck", equalTo(true));
    check(0, SEEN).then().statusCode(200);
    openRequest().then().body("signedForm.canCheck", equalTo(true));
    var before = checks();
    move(Status.SENT, null);
    openRequest().then().body("signedForm.canCheck", equalTo(false));
    assertRefused(check(1, "Something else"), 409, "pack-sent");
    // Also when that one was closed since then, and another one of the same form wasn't sent yet.
    helper.asAdministrator(
        """
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id)
        SELECT gen_random_uuid(), pack_id, '%s', 'QQQ-QQQ', 'WAITING_FOR_SIGNATURE', status_since,
          created_at, practice_id FROM transfers.request WHERE id = '%s'\
        """
            .formatted(both.other().directoryEntry(), request));
    move(Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    assertRefused(check(1, "Something else"), 409, "pack-sent");
    assertThat(checks()).isEqualTo(before);
  }

  @ParameterizedTest
  @ValueSource(strings = {"CLOSED", "COMPLETE"})
  void whenEverythingEndedNothingIsCheckedOrCorrected(Status end) {
    signedBySomeoneElse();
    endAs(end);
    openRequest().then().body("signedForm.canCheck", equalTo(false));
    assertRefused(check(0, SEEN), 409, "pack-ended");
    assertThat(checks()).isEmpty();
    helper.asAdministrator(
        """
        INSERT INTO transfers.signer_check (pack_id, seen, checked_by, checked_at, practice_id)
        SELECT pack_id, 'Her licence', '%s', now(), practice_id FROM transfers.signer\
        """
            .formatted(staff.id()));
    var before = checks();
    openRequest().then().body("signedForm.canCheck", equalTo(false));
    assertRefused(check(1, SEEN), 409, "pack-ended");
    assertThat(checks()).isEqualTo(before);
  }

  private void endAs(Status end) {
    helper.asAdministrator(
        "UPDATE transfers.request SET status = '%s', closed_reason = %s, sent_to = 'a@old.example', sent_mark = gen_random_uuid() WHERE id = '%s'"
            .formatted(end, end == Status.CLOSED ? "'CLOSED_BY_STAFF'" : "NULL", request));
  }

  @Test
  void onlyWhoeverSignedForSomebodyElseIsChecked() {
    assertRefused(check(0, SEEN), 404, "not-found");
    visit("/sign", readyToSign(help("Kim Helper"), null)).then().statusCode(204);
    assertRefused(check(0, SEEN), 404, "not-found");
    assertThat(checks()).isEmpty();
  }

  @Test
  void nobodyElseReachesTheCheck() {
    signedBySomeoneElse();
    var other = practices.person(both.other(), "STAFF");
    var theirs = practices.sessionOf(other);
    assertRefused(check(theirs, both.one().id(), pack, other.email(), 0, SEEN), 404, "not-found");
    assertRefused(check(theirs, both.other().id(), pack, other.email(), 0, SEEN), 404, "not-found");
    // An old page of somebody who was signed in before.
    assertRefused(check(session, both.one().id(), pack, other.email(), 0, SEEN), 404, "not-found");
    assertThat(checks()).isEmpty();
  }

  // LOOKS_LIKE_NUMBER

  @Test
  void aNumberOfADocumentIsRefusedAndWrittenNowhere() {
    signedBySomeoneElse();
    var refused = check(0, "Passport " + NUMBER);
    assertRefused(refused, 422, "signer-check-wrong");
    refused.then().body("why", equalTo("LOOKS_LIKE_NUMBER"));
    check(0, " \u200b - ").then().statusCode(422).body("why", equalTo("MISSING"));
    check(0, "a".repeat(501)).then().statusCode(422).body("why", equalTo("TOO_LONG"));
    assertThat(checks()).isEmpty();
    assertThat(helper.history()).noneMatch(entry -> entry.startsWith("SIGNER_CHECK"));
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM core.history WHERE details::text LIKE '%1234567%'"))
        .containsExactly("0");
    check(0, "Passport, seen on 24/12/2026. She is 45 and has 2 children.").then().statusCode(200);
  }

  // MESSAGES

  @Test
  void messagesForThePatientGoToWhoeverSigned() {
    assertThat(contact()).isEqualTo(new PatientContact(NAME, EMAIL, null));
    someoneElseSigns();
    // Nobody knows yet who it will be.
    assertThat(contact()).isEqualTo(new PatientContact(NAME, EMAIL, null));
    visit("/sign", readyToSign(parent(), null)).then().statusCode(204);
    assertThat(contact()).isEqualTo(new PatientContact(SIGNER, SIGNER_EMAIL, SIGNER_PHONE));
  }

  @Test
  void messagesForAPatientWithAHelperGoToThePatient() {
    visit("/sign", readyToSign(help(HELPER), null)).then().statusCode(204);
    assertThat(contact()).isEqualTo(new PatientContact(NAME, EMAIL, null));
  }

  private PatientContact contact() {
    return inPractice(connection -> PatientContact.ofRequest(connection, request));
  }

  /** The release before this one names nobody, and there only Patients could sign. */
  @Test
  void anEntryFromBeforeSaysThatThePatientSigned() {
    visit("/sign", readyToSign(help(HELPER), null)).then().statusCode(204);
    helper.asAdministrator(
        "UPDATE core.history SET details = details - 'SIGNER' WHERE type = 'SIGNING_FINISHED'");
    openRequest()
        .then()
        .body("history.find { it.event == 'SIGNING_FINISHED' }.signedBy", equalTo("PATIENT"));
  }
}
