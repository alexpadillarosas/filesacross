package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.How;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.SignedPapers;
import com.filesacross.server.testing.SignedPapers.Desk;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.StoredFiles;
import com.filesacross.server.testing.TestUploads;
import com.filesacross.transfers.requests.Sendings;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A form that somebody signs on paper: printed for one Old Practice, and confirmed by Staff for one
 * Request (Story 4.11).
 */
@ServerTest
class PaperFormTest extends PaperCase {

  @Inject Sendings sendings;

  private static final String SEEN = remember("An invented licence, seen at the desk");

  private Response confirm(Desk by, String file, int version, Object... changes) {
    var typed = papers.typed(file, version);
    for (var at = 0; at < changes.length; at += 2) {
      typed.put(changes[at].toString(), changes[at + 1]);
    }
    return by.post("/confirm", typed);
  }

  private static void assertVersion(Response answer, String why, Integer newest) {
    assertRefused(answer, 409, "paper-version");
    assertThat(answer.jsonPath().getString("why")).isEqualTo(why);
    assertThat((Integer) answer.jsonPath().get("newest")).isEqualTo(newest);
  }

  private static void assertWrong(Response answer, String... wrong) {
    assertRefused(answer, 422, "paper-wrong");
    assertThat(answer.jsonPath().<String>getList("wrong")).containsExactlyInAnyOrder(wrong);
    assertThat(answer.jsonPath().<String>getList("who")).isEmpty();
  }

  // PRINT

  @Test
  void eachPaperNamesOneOldPracticeAndNoOther() {
    var pack = prepared(patient("previousName", "Zelda Invented-Before"), harbour, hill, river);
    var names = Map.of(harbour, HARBOUR, hill, HILL, river, RIVER);
    var phones = Map.of(harbour, "5550 1301", hill, "5550 1302", river, "5550 1303");
    var places = new HashMap<Integer, Desk>();
    for (var entry : List.of(harbour, hill, river)) {
      var by = desk(pack, entry);
      var printed = by.press("/print");
      printed.then().statusCode(200);
      var paper = printed.jsonPath();
      assertThat(printed.asString()).contains(names.get(entry), NAME, "23 April 1961");
      for (var other : names.keySet()) {
        if (!other.equals(entry)) {
          assertThat(printed.asString()).doesNotContain(names.get(other), phones.get(other));
        }
      }
      assertThat(paper.getString("reference"))
          .isEqualTo(one("SELECT reference FROM transfers.request WHERE id = '%s'", by.request()));
      assertThat(paper.getInt("version")).isEqualTo(1);
      assertThat(paper.getInt("of")).isEqualTo(3);
      assertThat(paper.getString("signing.date")).isEqualTo("Date");
      places.put(paper.getInt("place"), by);
    }
    assertThat(places).containsOnlyKeys(1, 2, 3);
    // The page leads on to the next one, and from the last one to none.
    assertThat(places.get(1).press("/print").jsonPath().getString("next"))
        .isEqualTo(places.get(2).request());
    assertThat(places.get(3).press("/print").jsonPath().getString("next")).isNull();
  }

  /** NO_CHECK. The scan of an older paper isn't stopped by that, and can't be sent either. */
  @Test
  void aPracticeThatNobodyCheckedPrintsNothing() {
    var by = desk(prepared(patient(), harbour), harbour);
    helper.asAdministrator("DELETE FROM core.practice_check");
    assertRefused(by.press("/print"), 403, "practice-not-checked");
    assertThat(one("SELECT count(*) FROM transfers.paper_print")).isEqualTo("0");
    by.post("/files/add", SignedPapers.file("scan.pdf", 5)).then().statusCode(200);
  }

  /** PRINT_AGAIN. */
  @Test
  void thePaperOfAnotherDayIsTheSameVersion() {
    var by = desk(prepared(patient(), harbour), harbour);
    assertThat(SignedPapers.print(by)).isEqualTo(1);
    clock.forward(Duration.ofDays(3));
    var later = papers.desk(practice, by.request(), staff);
    assertThat(SignedPapers.print(later)).isEqualTo(1);
    assertDone(confirm(later, papers.ready(later), 1, "signedOn", "24/12/2026"));
    assertThat(one("SELECT signed_on FROM transfers.paper_form")).isEqualTo("2026-12-24");
  }

  /** A page that is loaded again prints nothing new, but each time shows everything. */
  @Test
  void printingIsRecordedOnceInTenMinutesAndCountsAsAnOpeningEachTime() {
    var by = desk(prepared(patient(), harbour), harbour);
    helper.asAdministrator("DELETE FROM transfers.request_opening");
    SignedPapers.print(by);
    clock.forward(Duration.ofMinutes(10).minusMillis(1));
    SignedPapers.print(by);
    var printed = "FORM_PRINTED PERSON {\"NUMBER\": 1}";
    assertThat(historyOf(by)).containsExactly(printed);
    SignedPapers.print(desk(by, colleague));
    assertThat(historyOf(by)).containsExactly(printed, printed);
    clock.forward(Duration.ofMillis(1));
    SignedPapers.print(by);
    assertThat(historyOf(by)).containsExactly(printed, printed, printed);
    assertThat(one("SELECT count(*) FROM transfers.request_opening")).isEqualTo("4");
  }

  @Test
  void whoeverOpenedTooManyPrintsAndLooksAtNothing() {
    var by = desk(prepared(patient(), harbour), harbour);
    papers.pass(papers.attach(by, SignedPapers.SCAN));
    helper.asAdministrator(
        """
        DELETE FROM transfers.request_opening;
        INSERT INTO core.setting VALUES ('request-opening.per-day', 200);
        INSERT INTO transfers.request_opening (id, request_id, opened_by, page_id, opened_at,
            practice_id)
          SELECT gen_random_uuid(), '%s', '%s', gen_random_uuid(), '%s', '%s'
          FROM generate_series(1, 200)\
        """
            .formatted(by.request(), staff.id(), clock.instant(), practice.id()));
    var before = historyOf(by);
    for (var what : List.of("/print", "/look")) {
      var refused = by.press(what);
      assertRefused(refused, 429, "opening-limit");
      assertThat(refused.jsonPath().getString("nextAt")).isEqualTo("2026-12-25T01:00:00Z");
    }
    assertThat(historyOf(by)).isEqualTo(before);
    assertThat(one("SELECT count(*) FROM transfers.paper_print")).isEqualTo("0");
    assertThat(one("SELECT count(*) FROM transfers.request_opening")).isEqualTo("200");
    // It is the limit of one person.
    desk(by, colleague).press("/print").then().statusCode(200);
  }

  // ATTACH

  @Test
  void aConfirmedScanSignsItsOwnRequestAlone() {
    var pack = prepared(patient(), harbour, hill);
    var by = desk(pack, harbour);
    var other = desk(pack, hill);
    var columns = "concat_ws(' ', status, status_since, sign_by, send_by, sending_version)";
    var before = one("SELECT %s FROM transfers.request WHERE id = '%s'", columns, other.request());
    var version = SignedPapers.print(by);
    var content = "%PDF-invented".repeat(5000).getBytes(StandardCharsets.UTF_8);
    // One attaches it, and another one looks at it and confirms it.
    var file = papers.attach(by, content);
    papers.pass(file);
    var second = desk(by, colleague);
    var looked = second.press("/look");
    looked.then().statusCode(200);
    assertThat(looked.asByteArray()).isEqualTo(content);
    assertThat(looked.header("Content-Disposition"))
        .isEqualTo(
            "attachment; filename=\"%s-form.pdf\""
                .formatted(
                    one("SELECT reference FROM transfers.request WHERE id = '%s'", by.request())));
    assertDone(confirm(second, file, version));

    assertThat(statusOf(by)).isEqualTo("READY_TO_SEND");
    assertThat(one("SELECT %s FROM transfers.request WHERE id = '%s'", columns, other.request()))
        .isEqualTo(before);
    // The day on the paper begins at 13:00 of the day before, and six months later it is winter.
    assertThat(
            one(
                """
                SELECT to_char(send_by AT TIME ZONE 'UTC', 'YYYY-MM-DD HH24:MI:SS')
                FROM transfers.request WHERE id = '%s'\
                """,
                by.request()))
        .isEqualTo("2027-06-23 14:00:00");
    assertThat(
            one(
                """
                SELECT concat_ws(' ', purpose, state, size, encode(hash, 'hex'), subject_id)
                FROM core.stored_file\
                """))
        .isEqualTo(
            "PAPER_FORM STORED %d %s %s"
                .formatted(
                    content.length,
                    HexFormat.of().formatHex(TestUploads.sha256(content)),
                    by.request()));
    assertThat(StoredFiles.read(one("SELECT stored_name FROM core.stored_file")))
        .isEqualTo(content);
    assertThat(historyOf(by))
        .containsExactly(
            "FORM_PRINTED PERSON {\"NUMBER\": 1}",
            "PAPER_FORM_ATTACHED PERSON {}",
            "PAPER_FORM_OPENED PERSON {\"FILE\": \"%s\"}".formatted(file),
            "PAPER_FORM_CONFIRMED PERSON {\"FILE\": \"%s\", \"NUMBER\": 1}".formatted(file));
    assertThat(
            helper.asAdministrator(
                """
                SELECT actor_id FROM core.history WHERE type LIKE 'PAPER_FORM%' ORDER BY happened_at,
                  xmin::text::bigint, cmin::text::bigint\
                """))
        .containsExactly(
            staff.id().toString(), colleague.id().toString(), colleague.id().toString());
    assertThat(scanState(file)).isEqualTo("REMOVING");
    var page = page(by);
    assertThat(page.getString("paperForm.signedOn")).isEqualTo("2026-12-24");
    assertThat(page.getString("paperForm.by")).isEqualTo("Invented Person " + colleague.id());
    assertThat(page.getString("signedForm")).isNull();
    assertThat(page.getList("sending.missing")).isEmpty();
  }

  /** And it says the same, whoever asks: nothing takes its place. */
  @Test
  void whatWasConfirmedCannotBeReplaced() {
    var by = desk(prepared(patient(), harbour), harbour);
    papers.sign(by);
    var before =
        helper.asAdministrator(
            """
            SELECT t::text FROM transfers.paper_form t UNION ALL SELECT t::text FROM core.stored_file t
            UNION ALL SELECT t::text FROM transfers.request t ORDER BY 1\
            """);
    assertRefused(by.post("/files/add", SignedPapers.file("scan.pdf", 5)), 409, "files-closed");
    assertRefused(by.press("/files/" + UUID.randomUUID() + "/remove"), 409, "files-closed");
    assertRefused(by.press("/print"), 409, "request-changed");
    assertThat(
            helper.asAdministrator(
                """
                SELECT t::text FROM transfers.paper_form t UNION ALL SELECT t::text FROM core.stored_file t
                UNION ALL SELECT t::text FROM transfers.request t ORDER BY 1\
                """))
        .isEqualTo(before);
    assertThat(by.press("/look").asByteArray()).isEqualTo(SignedPapers.SCAN);
    assertThat(historyOf(by)).endsWith("SIGNED_FORM_OPENED PERSON {}");
  }

  /** The answer was lost. Another scan, or anything else that differs, is no repeat. */
  @Test
  void theSamePressAgainSaysTheSame() {
    var by = desk(prepared(patient(), harbour), harbour);
    var version = SignedPapers.print(by);
    var file = papers.ready(by);
    assertDone(confirm(by, file, version, "helper", "Hal Invented"));
    var history = historyOf(by);
    assertDone(confirm(by, file, version, "helper", " Hal Invented "));
    assertRefused(confirm(by, file, version), 409, "request-changed");
    assertRefused(
        confirm(by, UUID.randomUUID().toString(), version, "helper", "Hal Invented"),
        409,
        "request-changed");
    assertRefused(
        confirm(by, file, version, "helper", "Hal Invented", "signedOn", "23/12/2026"),
        409,
        "request-changed");
    assertRefused(
        confirm(desk(by, colleague), file, version, "helper", "Hal Invented"),
        409,
        "request-changed");
    assertThat(historyOf(by)).isEqualTo(history);
    assertThat(one("SELECT count(*) FROM core.stored_file")).isEqualTo("1");
  }

  // CHANGED

  /** The number is right, and nobody has printed again. So only the details can refuse it. */
  @ParameterizedTest
  @CsvSource({
    "name, Zelda Invented-Papers",
    "dateOfBirth, 24/4/1961",
    "previousName, Zelda Invented-Before",
    "email, zelda@patient.example",
    "phone, 0491 570 156"
  })
  void aPaperWithOldDetailsIsNotConfirmed(String detail, String value) {
    var pack = prepared(patient(), harbour);
    var by = desk(pack, harbour);
    var version = SignedPapers.print(by);
    var file = papers.ready(by);
    correct(pack, patient(detail, value), harbour).then().statusCode(200);
    assertVersion(confirm(by, file, version), "DETAILS_CHANGED", null);
    assertNotConfirmed(by, file);

    assertThat(SignedPapers.print(by)).isEqualTo(2);
    assertVersion(confirm(by, file, 1), "OLDER", 2);
    assertDone(confirm(by, file, 2));
  }

  @Test
  void anotherOldPracticeOnTheFormChangesNoPaper() {
    var pack = prepared(patient(), harbour, hill);
    var by = desk(pack, harbour);
    var version = SignedPapers.print(by);
    correct(pack, patient(), harbour, river).then().statusCode(200);
    assertThat(SignedPapers.print(by)).isEqualTo(version);
    assertDone(confirm(by, papers.ready(by), version));
  }

  // WRONG_VERSION

  /** A number that none of ours has was mistyped, so nobody must sign again. */
  @ParameterizedTest
  @ValueSource(ints = {3, 0, -1, 1000})
  void aVersionThatWasNeverPrintedIsUnknown(int version) {
    var pack = prepared(patient(), harbour);
    var by = desk(pack, harbour);
    SignedPapers.print(by);
    correct(pack, patient("phone", "0491 570 156"), harbour).then().statusCode(200);
    assertThat(SignedPapers.print(by)).isEqualTo(2);
    var file = papers.ready(by);
    assertVersion(confirm(by, file, version), "UNKNOWN", null);
    assertNotConfirmed(by, file);
  }

  @Test
  void withoutAnyPrintNoVersionIsKnown() {
    var by = desk(prepared(patient(), harbour), harbour);
    var file = papers.ready(by);
    assertVersion(confirm(by, file, 1), "UNKNOWN", null);
    assertNotConfirmed(by, file);
  }

  /** The newest one counts, also when an older one says the same. */
  @Test
  void detailsThatWereChangedBackAreAThirdVersion() {
    var pack = prepared(patient(), harbour);
    var by = desk(pack, harbour);
    assertThat(SignedPapers.print(by)).isEqualTo(1);
    correct(pack, patient("phone", "0491 570 156"), harbour).then().statusCode(200);
    assertThat(SignedPapers.print(by)).isEqualTo(2);
    correct(pack, patient(), harbour).then().statusCode(200);
    assertThat(SignedPapers.print(by)).isEqualTo(3);
    var file = papers.ready(by);
    assertVersion(confirm(by, file, 1), "OLDER", 3);
    assertDone(confirm(by, file, 3));
  }

  /** The age on the day of the signature counts, whenever somebody confirms it. */
  @Test
  void aBirthdayBetweenPrintingAndSigning() {
    var pack = prepared(patient("dateOfBirth", "27/12/2008"), harbour, hill);
    var first = desk(pack, harbour);
    var second = desk(pack, hill);
    assertThat(SignedPapers.print(first)).isEqualTo(1);
    assertThat(SignedPapers.print(second)).isEqualTo(1);
    clock.forward(Duration.ofDays(4));
    first = papers.desk(practice, first.request(), staff);
    second = papers.desk(practice, second.request(), staff);
    assertDone(confirm(first, papers.ready(first), 1, "signedOn", "26/12/2026"));
    var file = papers.ready(second);
    assertVersion(confirm(second, file, 1, "signedOn", "27/12/2026"), "GROWN_UP", null);
    assertThat(statusOf(second)).isEqualTo("WAITING_FOR_SIGNATURE");
    assertThat(SignedPapers.print(second)).isEqualTo(2);
    assertDone(confirm(second, file, 2, "signedOn", "28/12/2026"));
  }

  // DATE

  /** All days are those of the practice, and not those of Sydney or of this server. */
  @Test
  void theDayOfTheSignatureInPerth() {
    helper.asAdministrator("UPDATE core.practice SET time_zone = 'Australia/Perth'");
    clock.stopAt(Instant.parse("2026-12-24T15:30:00Z"));
    signInAgain();
    var by = desk(prepared(patient(), harbour), harbour);
    var version = SignedPapers.print(by);
    var file = papers.ready(by);
    assertWrong(confirm(by, file, version, "signedOn", "23/12/2026"), "DATE_BEFORE_PRINT");
    assertWrong(confirm(by, file, version, "signedOn", "25/12/2026"), "DATE_IN_FUTURE");
    assertNotConfirmed(by, file);
    clock.stopAt(Instant.parse("2026-12-24T15:59:59.999Z"));
    assertWrong(confirm(by, file, version, "signedOn", "25/12/2026"), "DATE_IN_FUTURE");
    clock.stopAt(Instant.parse("2026-12-24T16:00:00Z"));
    // Printed again on the next day. The first time counts.
    assertThat(SignedPapers.print(by)).isEqualTo(version);
    assertThat(one("SELECT count(*) FROM core.stored_file")).isEqualTo("0");
    assertDone(confirm(by, file, version, "signedOn", "24/12/2026"));
    assertThat(
            one(
                "SELECT extract(epoch FROM send_by)::bigint FROM transfers.request WHERE id = '%s'",
                by.request()))
        .isEqualTo(String.valueOf(Instant.parse("2027-06-23T16:00:00Z").getEpochSecond()));
  }

  @Test
  void theFirstPrintOfTheNewestVersionIsTheEarliestDay() {
    var pack = prepared(patient(), harbour);
    var by = desk(pack, harbour);
    SignedPapers.print(by);
    clock.forward(Duration.ofDays(1));
    signInAgain();
    by = papers.desk(practice, by.request(), staff);
    correct(pack, patient("phone", "0491 570 156"), harbour).then().statusCode(200);
    assertThat(SignedPapers.print(by)).isEqualTo(2);
    var file = papers.ready(by);
    assertWrong(confirm(by, file, 2, "signedOn", "24/12/2026"), "DATE_BEFORE_PRINT");
    // Of an older version, its number is what is wrong.
    assertVersion(confirm(by, file, 1, "signedOn", "24/12/2026"), "OLDER", 2);
    assertDone(confirm(by, file, 2, "signedOn", "2026-12-25"));
  }

  /** With this signature nothing could be sent any more. */
  @ParameterizedTest
  @CsvSource({"2027-06-23T13:59:59.999Z, true", "2027-06-23T14:00:00Z, false"})
  void aSignatureIsGoodForSixMonths(Instant at, boolean isGood) {
    var by = desk(prepared(patient(), harbour), harbour);
    var version = SignedPapers.print(by);
    clock.stopAt(at);
    by = papers.desk(practice, by.request(), staff);
    var file = papers.ready(by);
    var answer = confirm(by, file, version, "signedOn", "24/12/2026");
    if (isGood) {
      assertDone(answer);
    } else {
      assertWrong(answer, "DATE_TOO_OLD");
      assertNotConfirmed(by, file);
      assertThat(one("SELECT count(*) FROM core.stored_file")).isEqualTo("0");
    }
  }

  // What somebody says about it

  @Test
  void everythingThatIsWrongIsSaidAtOnce() {
    var by = desk(prepared(patient(), harbour), harbour);
    var version = SignedPapers.print(by);
    var file = papers.ready(by);
    assertWrong(
        by.post(
            "/confirm",
            Map.of(
                "file", file,
                "signedOn", "31/2/2026",
                "readable", false,
                "signed", false,
                "rightForm", false)),
        "VERSION_MISSING",
        "DATE_WRONG",
        "NOT_READABLE",
        "NOT_SIGNED",
        "NOT_THE_RIGHT_FORM");
    assertWrong(confirm(by, file, version, "readable", false), "NOT_READABLE");
    assertWrong(confirm(by, file, version, "signed", false), "NOT_SIGNED");
    assertWrong(confirm(by, file, version, "rightForm", false), "NOT_THE_RIGHT_FORM");
    assertWrong(confirm(by, file, version, "signedOn", ""), "DATE_WRONG");
    assertNotConfirmed(by, file);
    assertThat(one("SELECT count(*) FROM core.stored_file")).isEqualTo("0");
  }

  /** Our page shows the questions only afterwards. Another program can ask without it. */
  @Test
  void onlyWhoeverLookedAtThisScanConfirmsIt() {
    var by = desk(prepared(patient(), harbour), harbour);
    var version = SignedPapers.print(by);
    var second = desk(by, colleague);
    var file = papers.ready(second);
    assertWrong(confirm(by, file, version), "NOT_LOOKED_AT");
    by.press("/look").then().statusCode(200);
    var next = papers.attach(by, "Another scan".getBytes(StandardCharsets.UTF_8));
    papers.pass(next);
    assertRefused(confirm(by, file, version), 409, "files-changed");
    assertWrong(confirm(by, next, version), "NOT_LOOKED_AT");
    assertNotConfirmed(by, next);
  }

  // SIGNER

  @ParameterizedTest
  @CsvSource({
    "PARENT, , true",
    "GUARDIAN, , false",
    "ATTORNEY, , true",
    "OTHER, 'Aunt, who cares for her', false"
  })
  void whoeverSignedForThePatientIsCheckedBeforeAnythingIsSent(
      String authority, String words, boolean isEmail) {
    var by = desk(prepared(patient("someoneElseSigns", "true"), harbour), harbour);
    var version = SignedPapers.print(by);
    var file = papers.ready(by);
    var signer = new HashMap<String, Object>();
    signer.put("name", "  " + SignedPapers.SIGNER + " ");
    signer.put(isEmail ? "email" : "phone", isEmail ? SignedPapers.SIGNER_EMAIL : "0491 570 157");
    signer.put("authority", authority);
    signer.put("words", words);
    assertDone(confirm(by, file, version, "signer", signer));
    assertThat(
            one(
                """
                SELECT concat_ws('|', signer_name, signer_email, signer_phone, authority,
                  authority_words, helper_name) FROM transfers.paper_form\
                """))
        .isEqualTo(
            String.join(
                    "|",
                    SignedPapers.SIGNER,
                    isEmail ? SignedPapers.SIGNER_EMAIL : "0491570157",
                    authority)
                + (words == null ? "" : "|" + words));

    assertThat(page(by).getList("sending.missing")).containsExactly("SIGNER_CHECK");
    assertRefused(send(by), 409, "request-not-ready");
    assertChecked(by, 0);
    assertThat(page(by).getString("paperForm.check.seen")).isEqualTo(SEEN);
    assertDone(send(by));
  }

  private void assertChecked(Desk by, int version) {
    postIn(
            by.session(),
            base() + "/requests/" + by.request() + "/paper-form/signer-check",
            Map.of("typedBy", staff.email(), "version", version, "seen", SEEN))
        .then()
        .statusCode(200);
  }

  @Test
  void eachMistakeAboutTheSignerIsNamed() {
    var by = desk(prepared(patient("someoneElseSigns", "true"), harbour), harbour);
    var version = SignedPapers.print(by);
    var file = papers.ready(by);
    var wrong = new HashMap<Map<String, Object>, Set<String>>();
    wrong.put(Map.of(), Set.of("NAME_MISSING", "CONTACT_MISSING", "AUTHORITY_MISSING"));
    wrong.put(signer("name", "a".repeat(201)), Set.of("NAME_TOO_LONG"));
    wrong.put(signer("name", "Pia PA1234567"), Set.of("NAME_LIKE_NUMBER"));
    wrong.put(signer("name", "Pia: Invented"), Set.of("NAME_OTHER_SIGNS"));
    wrong.put(signer("email", "pia.example"), Set.of("EMAIL_WRONG"));
    wrong.put(signer("phone", "12345"), Set.of("PHONE_WRONG"));
    wrong.put(signer("authority", "OTHER"), Set.of("AUTHORITY_WORDS_MISSING"));
    wrong.forEach((signer, why) -> {
      var refused = confirm(by, file, version, "signer", signer);
      assertRefused(refused, 422, "paper-wrong");
      assertThat(Set.copyOf(refused.jsonPath().<String>getList("who"))).isEqualTo(why);
      assertThat(refused.jsonPath().<String>getList("wrong")).isEmpty();
    });
    assertNotConfirmed(by, file);
    assertThat(one("SELECT count(*) FROM core.stored_file")).isEqualTo("0");
  }

  private static Map<String, Object> signer(String what, String value) {
    var signer = SignedPapers.signer();
    signer.put(what, value);
    return signer;
  }

  @Test
  void aHelperIsNamedAndThePatientSigns() {
    var by = desk(prepared(patient(), harbour), harbour);
    var version = SignedPapers.print(by);
    var file = papers.ready(by);
    var refused = confirm(by, file, version, "helper", "");
    assertRefused(refused, 422, "paper-wrong");
    assertThat(refused.jsonPath().<String>getList("who")).containsExactly("HELPER_MISSING");
    assertDone(confirm(by, file, version, "helper", "Hal Invented"));
    assertThat(page(by).getString("paperForm.helper")).isEqualTo("Hal Invented");
    assertThat(page(by).getList("sending.missing")).isEmpty();
  }

  /** OTHER_KIND: the page asked for the other one. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whoeverSignsIsWhoThePaperSays(boolean isSomeoneElse) {
    var by = desk(prepared(patient("someoneElseSigns", "" + isSomeoneElse), harbour), harbour);
    var version = SignedPapers.print(by);
    var file = papers.ready(by);
    assertRefused(
        isSomeoneElse
            ? confirm(by, file, version)
            : confirm(by, file, version, "signer", SignedPapers.signer()),
        409,
        "request-changed");
    assertNotConfirmed(by, file);
  }

  // MIXED

  /** The check of one signer says nothing about the other one. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void eachFormHasItsOwnSignerAndCheck(boolean isPaperChecked) {
    var pack = prepared(patient("someoneElseSigns", "true"), harbour, hill);
    var onPaper = desk(pack, harbour);
    var onScreen = desk(pack, hill);
    papers.sign(onPaper);
    // This checks whoever signed on the screen.
    requests.sign(practice.withPack(pack), How.PARENT);
    if (isPaperChecked) {
      assertChecked(onPaper, 0);
      helper.asAdministrator("DELETE FROM transfers.signer_check");
    }
    var checked = isPaperChecked ? onPaper : onScreen;
    var unchecked = isPaperChecked ? onScreen : onPaper;
    assertThat(page(checked).getList("sending.missing")).isEmpty();
    assertThat(page(unchecked).getList("sending.missing")).containsExactly("SIGNER_CHECK");
    assertRefused(send(unchecked), 409, "request-not-ready");
    assertDone(send(checked));
  }

  /** The list says it with SQL of its own, once the address of both was replaced. */
  @ParameterizedTest
  @ValueSource(strings = {"signer_check", "paper_signer_check"})
  void theListAsksForTheCheckOfTheRightSigner(String lost) {
    var pack = prepared(patient("someoneElseSigns", "true"), harbour, hill);
    var onPaper = desk(pack, harbour);
    var onScreen = desk(pack, hill);
    papers.sign(onPaper);
    assertChecked(onPaper, 0);
    requests.sign(practice.withPack(pack), How.PARENT);
    for (var one : List.of(onPaper, onScreen)) {
      assertDone(send(one));
      clock.forward(Duration.ofSeconds(10));
      sendings.runDue();
    }
    practices.replaceAddress(practice, harbour, "new.harbour@old.example");
    practices.replaceAddress(practice, hill, "new.hill@old.example");
    assertThat(toSendAgain()).containsExactlyInAnyOrder(onPaper.request(), onScreen.request());
    helper.asAdministrator("DELETE FROM transfers." + lost);
    assertThat(toSendAgain())
        .containsExactly(lost.equals("signer_check") ? onPaper.request() : onScreen.request());
  }

  private List<String> toSendAgain() {
    var list =
        postIn(practices.sessionOf(staff), base() + "/requests/list", Map.of("list", "OPEN"));
    list.then().statusCode(200);
    return list.jsonPath().getList("requests.findAll { it.toSendAgain }.id");
  }

  /** And the other way round: the screen first, and then there is nothing left for a paper. */
  @Test
  void onceTheFormIsSignedOnAScreenNoPaperCounts() {
    var pack = prepared(patient(), harbour, hill);
    var by = desk(pack, harbour);
    var version = SignedPapers.print(by);
    var file = papers.ready(by);
    requests.sign(practice.withPack(pack), How.DRAWN);
    assertThat(scanState(file)).isEqualTo("REMOVING");
    assertRefused(confirm(by, file, version), 409, "form-signed");
    assertRefused(by.press("/look"), 404, "not-found");
    assertThat(one("SELECT count(*) FROM transfers.paper_form")).isEqualTo("0");
  }

  /**
   * LINKS_END: the form that is open names too much now. A new code names only what is left, and so
   * does its signature.
   */
  @Test
  void everyWayToTheFormOnAScreenEnds() {
    var pack = prepared(patient(), harbour, hill);
    var emailed =
        postIn(
            session,
            base() + "/signing-packs/" + pack + "/form/email",
            Map.of("typedBy", staff.email(), "address", OpenedRequests.EMAIL));
    assertThat(emailed.statusCode()).as(emailed.asString()).isLessThan(300);
    var code =
        postIn(
            session,
            base() + "/signing-packs/" + pack + "/form/code",
            Map.of("typedBy", staff.email(), "device", "TABLET"));
    code.then().statusCode(200);
    var alive =
        "SELECT count(*) FROM core.access_grant WHERE subject_id = '"
            + pack
            + "' AND ended_at IS NULL";
    assertThat(one(alive)).isEqualTo("2");
    var waiting =
        "SELECT count(*) FROM core.email WHERE template = 'FORM_TO_SIGN' AND state = 'WAITING'";
    assertThat(one(waiting)).isEqualTo("1");

    papers.sign(desk(pack, harbour));
    assertThat(
            helper.asAdministrator(
                "SELECT end_reason FROM core.access_grant WHERE subject_id = '" + pack + "'"))
        .containsExactly("SIGNED_ON_PAPER", "SIGNED_ON_PAPER");
    assertThat(one(waiting)).isEqualTo("0");

    var open = practice.withPack(pack);
    var cookie = SignInHelper.VISITOR + "=" + practices.openForm(open);
    var shown =
        Sites.on(Sites.VISITOR_HOST)
            .header("Cookie", cookie)
            .get("/api/visitor/forms/" + open.openForm());
    shown.then().statusCode(200);
    assertThat(shown.asString()).contains(HILL).doesNotContain(HARBOUR);
    requests.sign(practice.withPack(pack), How.DRAWN);
    assertThat(
            helper.asAdministrator(
                "SELECT entry_id FROM transfers.signed_recipient WHERE pack_id = '" + pack + "'"))
        .containsExactly(hill.toString());
    assertThat(statusOf(desk(pack, harbour))).isEqualTo("READY_TO_SEND");
    assertThat(statusOf(desk(pack, hill))).isEqualTo("READY_TO_SEND");
  }

  // Who can do it

  /** An old page of somebody else, a program without it, and another practice. */
  @Test
  void onlyWhoeverIsSignedInHereDoesAnything() {
    var by = desk(prepared(patient(), harbour), harbour);
    var version = SignedPapers.print(by);
    var file = papers.ready(by);
    var presses =
        Map.of(
            "/print",
            Map.<String, Object>of(),
            "/look",
            Map.<String, Object>of(),
            "/files/add",
            SignedPapers.file("scan.pdf", 5),
            "/files/" + file + "/part",
            Map.<String, Object>of("number", 1, "checksum", "00".repeat(32)),
            "/files/" + file + "/continue",
            Map.<String, Object>of("parts", List.of()),
            "/files/" + file + "/finish",
            Map.<String, Object>of(),
            "/files/" + file + "/remove",
            Map.<String, Object>of(),
            "/confirm",
            papers.typed(file, version));
    var stranger = practices.person(both.other(), "STAFF");
    var ofStranger = practices.sessionOf(stranger);
    practices.checkCompletely(both.other(), "0255501198");
    var before = historyOf(by);
    presses.forEach((what, body) -> {
      var path = base() + "/requests/" + by.request() + "/paper-form" + what;
      var pressed = new HashMap<>(body);
      assertRefused(postIn(by.session(), path, pressed), 400, "bad-request");
      pressed.put("pressedBy", colleague.email());
      assertRefused(postIn(by.session(), path, pressed), 404, "not-found");
      pressed.put("pressedBy", stranger.email());
      assertRefused(postIn(ofStranger, path, pressed), 404, "not-found");
      // Also under the address of the own practice.
      assertRefused(
          postIn(
              ofStranger,
              path.replace(practice.id().toString(), both.other().id().toString()),
              pressed),
          404,
          "not-found");
    });
    assertThat(historyOf(by)).isEqualTo(before);
    assertNotConfirmed(by, file);
  }

  /** Nobody who helps a practice sees any of it, or hears that there is something. */
  @Test
  void whoeverHelpsThePracticeReachesNothing() {
    var by = desk(prepared(patient(), harbour), harbour);
    papers.ready(by);
    var superAdmin = helper.signedIn(helper.account());
    var help = SignInHelper.startHelping(superAdmin, practice.id());
    var path = base() + "/requests/" + by.request() + "/paper-form";
    for (var what : List.of("", "/print", "/look", "/files/add", "/confirm")) {
      SignInHelper.callHelping(
              superAdmin,
              help,
              what.isEmpty() ? "GET" : "POST",
              path + what,
              what.isEmpty() ? null : Map.of("pressedBy", SignInHelper.EMAIL))
          .then()
          .statusCode(404)
          .body("code", equalTo("not-found"));
    }
  }
}
