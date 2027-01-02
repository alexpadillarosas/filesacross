package com.filesacross.server.staff;

import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.Template;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The words of the emails, by the Super Admin (Story 6.1, G-25). WordsCheckTest has the rules. */
@ServerTest
class EmailWordsTest {

  private static final String ALL = "/api/staff/email-wordings";
  private static final String HOLD =
      "SELECT pg_advisory_xact_lock(hashtext('filesacross email words'))";
  private static final String GUEST = "guest.invented@elsewhere.example";
  private static final String INVITATION = "INVITATION";
  private static final String SUBJECT = "Come to FilesAcross";
  private static final String BODY =
      """
      Good day,

      {PRACTICE_NAME} would like you to join as {ROLE}.

      {LINK}

      It works once, for {DAYS}. Don't forward this email, because whoever opens the link first can use it.
      If you didn't expect this invitation, you can ignore it.\
      """;

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject EmailWorker worker;

  private Both both;
  private String superAdmin;

  @BeforeEach
  void twoPractices() {
    helper.startEmpty();
    superAdmin = helper.signedIn(helper.account());
    both = practices.add();
    helper.asAdministrator("TRUNCATE core.history");
    helper.asAdministrator("DELETE FROM core.email");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  /**
   * @param subject with the body, or both null for the standard words
   */
  private static Map<String, Object> form(String subject, String body, int seen) {
    var form = new HashMap<String, Object>();
    form.put("template", INVITATION);
    if (subject == null && body == null) {
      form.put("standard", true);
    } else {
      form.put("subject", subject);
      form.put("body", body);
    }
    form.put("seenVersion", seen);
    form.put("pressedBy", SignInHelper.EMAIL);
    return form;
  }

  private Response save(String subject, String body, int seen) {
    return postIn(superAdmin, ALL, form(subject, body, seen));
  }

  private Response preview(String template, String subject, String body) {
    return postIn(
        superAdmin,
        ALL + "/preview",
        Map.of("template", template, "subject", subject, "body", body));
  }

  private Response history() {
    return postIn(superAdmin, ALL + "/history", Map.of("template", INVITATION));
  }

  private Map<String, Object> shown(String template) {
    var answer = getIn(superAdmin, ALL);
    answer.then().statusCode(200);
    return answer.jsonPath().getMap("emails.find { it.template == '%s' }".formatted(template));
  }

  /**
   * Each of our emails is about something that its reader takes part in. None sells anything, and
   * none goes to those who said that they want to hear of FilesAcross: whoever adds the first such
   * email also adds the link to end them.
   */
  @Test
  void noneOfThemSellsAnything() {
    var answer = getIn(superAdmin, ALL);
    answer.then().statusCode(200).body("emails", hasSize(Template.values().length));
    for (var email : answer.jsonPath().<Map<String, Object>>getList("emails")) {
      var words = (email.get("standardSubject") + "\n" + email.get("standardBody"));
      assertThat(words)
          .as("" + email.get("template"))
          .doesNotContainPattern(
              "(?i)unsubscribe|\\bfree\\b|\\bnews|\\boffer|discount|hear (more|from|about)"
                  + "|email you about|sign up|\\btry (it|us|filesacross)|learn more");
      assertThat(Pattern.compile("\\S*(://|\\w\\.+\\w)\\S*").matcher(words).results())
          .allMatch(link -> link.group().matches("\\W*(secure\\.)?filesacross\\.com\\W*"));
    }
  }

  private void invite(String email) {
    postIn(
            superAdmin,
            "/api/staff/practices/%s/invitations".formatted(both.one().id()),
            Map.of("form", UUID.randomUUID(), "name", "Invented Guest", "email", email))
        .then()
        .statusCode(200);
  }

  private List<String> stored() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', template, version, coalesce(subject, 'standard'))
        FROM core.email_wording ORDER BY template, version\
        """);
  }

  private List<String> entries() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, actor_id IS NOT NULL, subject_id, details::text)
        FROM core.history WHERE type = 'EMAIL_WORDS_CHANGED' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """);
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  @Test
  void everyKindOfEmailIsThere() {
    var answer = getIn(superAdmin, ALL);
    answer.then().statusCode(200);
    assertThat(answer.jsonPath().getList("emails.template", String.class))
        .containsExactlyElementsOf(Arrays.stream(Template.values()).map(Enum::name).toList());
    for (var template : Template.values()) {
      var one = shown(template.name());
      assertThat(one)
          .containsEntry("version", 0)
          .containsEntry("standard", true)
          .containsEntry("fits", true)
          .containsEntry("audience", template.audience().name())
          .containsEntry("subject", one.get("standardSubject"))
          .containsEntry("body", one.get("standardBody"));
      assertThat((List<?>) one.get("fields")).hasSameSizeAs(template.fields());
      assertThat((List<?>) one.get("sentences")).isNotEmpty();
    }
  }

  /** Nothing in it is anybody's, and its link opens nothing. */
  @ParameterizedTest
  @EnumSource(Template.class)
  void aPreviewIsTheEmailWithInventedValues(Template template) {
    var now = shown(template.name());
    var answer =
        preview(template.name(), now.get("subject").toString(), now.get("body").toString());
    answer.then().statusCode(200);
    var all = answer.jsonPath().getString("subject") + "\n" + answer.jsonPath().getString("body");
    assertThat(all).doesNotContain("{", "}", both.one().name(), both.other().name());
    var link =
        List.of("INVITATION", "SIGN_IN_RESET", "REQUEST", "REQUEST_REMINDER")
            .contains(template.name());
    assertThat(all.contains("#example")).isEqualTo(link);
    assertThat(all.contains("#sign=example")).isEqualTo(template == Template.FORM_TO_SIGN);
    assertThat(stored()).isEmpty();
    assertThat(entries()).isEmpty();
  }

  @Test
  void savedWordsCountForTheNextEmail() {
    invite("first." + GUEST);
    save(SUBJECT, BODY, 0)
        .then()
        .statusCode(200)
        .body("version", equalTo(1))
        .body("standard", equalTo(false))
        .body("subject", equalTo(SUBJECT))
        .body("body", equalTo(BODY));
    invite("second." + GUEST);
    worker.sendDue();
    for (var email : SentEmails.all()) {
      if (email.to().startsWith("first.")) {
        // It was waiting already.
        assertThat(email.subject()).isEqualTo("Your invitation to FilesAcross");
      } else {
        assertThat(email.subject()).isEqualTo(SUBJECT);
        assertThat(email.text())
            .startsWith("Good day,\n\n" + both.one().name() + " would like you to join as")
            .contains("\n\nhttp")
            .doesNotContain("{");
        assertThat(SentEmails.tokenIn(email)).isNotBlank();
      }
    }
    assertThat(SentEmails.all()).hasSize(2);
    assertThat(entries())
        .containsExactly(
            "EMAIL_WORDS_CHANGED PERSON t {\"VERSION\": 1, \"TEMPLATE\": \"INVITATION\"}");
  }

  /** Each stays, and an earlier one that comes back is a new one. */
  @Test
  void everyVersionStays() {
    save(SUBJECT, BODY, 0).then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    save(null, null, 1)
        .then()
        .statusCode(200)
        .body("version", equalTo(2))
        .body("standard", equalTo(true))
        .body("subject", equalTo("Your invitation to FilesAcross"));
    clock.forward(Duration.ofMinutes(1));
    save(SUBJECT, BODY, 2).then().statusCode(200).body("version", equalTo(3));
    assertThat(stored())
        .containsExactly(
            "INVITATION 1 " + SUBJECT, "INVITATION 2 standard", "INVITATION 3 " + SUBJECT);
    history()
        .then()
        .statusCode(200)
        .body("versions", hasSize(3))
        .body("versions[0].version", equalTo(3))
        .body("versions[0].body", equalTo(BODY))
        .body("versions[0].at", equalTo(clock.instant().toString()))
        .body("versions[1].subject", nullValue())
        .body("versions[1].body", nullValue())
        // The Super Admin has no name.
        .body("versions.by", everyItem(equalTo(SignInHelper.EMAIL)))
        .body("more", equalTo(false));
  }

  /** The page shows the newest ones, and says that there are others. */
  @Test
  void manyVersionsAreNotAllShown() {
    helper.asAdministrator(
        """
        INSERT INTO core.email_wording (template, version, subject, body, made_by, made_at)
        SELECT 'INVITATION', n, 'Subject ' || n, 'Body', gen_random_uuid(), now()
        FROM generate_series(1, 51) n\
        """);
    history()
        .then()
        .statusCode(200)
        .body("versions", hasSize(50))
        .body("versions[0].version", equalTo(51))
        .body("versions[0].by", nullValue())
        .body("more", equalTo(true));
  }

  /** So that these follow when a release changes them. */
  @Test
  void theStandardWordsAreNeverKeptAsChosenOnes() {
    var standard = shown(INVITATION);
    save(SUBJECT, BODY, 0).then().statusCode(200);
    save(standard.get("standardSubject").toString(), standard.get("standardBody") + "\r\n ", 1)
        .then()
        .statusCode(200)
        .body("standard", equalTo(true));
    assertThat(stored()).endsWith("INVITATION 2 standard");
  }

  @Test
  void whoSawAnOlderVersionIsTold() {
    save(SUBJECT, BODY, 0).then().statusCode(200);
    assertRefused(save("Another subject", BODY, 0), 409, "email-words-changed");
    assertRefused(save(null, null, 0), 409, "email-words-changed");
    // The answer to the first try was lost.
    save(SUBJECT, BODY, 0).then().statusCode(200).body("version", equalTo(1));
    assertThat(stored()).containsExactly("INVITATION 1 " + SUBJECT);
    assertThat(entries()).hasSize(1);
  }

  @Test
  void ofTwoAtOnceTheSecondIsTold() throws Exception {
    var answers =
        helper.whileLocked(HOLD, () -> save(SUBJECT, BODY, 0), () -> save("Another", BODY, 0));
    assertThat(answers.get(0).get().statusCode()).isEqualTo(200);
    assertRefused(answers.get(1).get(), 409, "email-words-changed");
    assertThat(stored()).containsExactly("INVITATION 1 " + SUBJECT);
  }

  @Test
  void aSuperAdminWhoIsResetWhileWaitingChangesNothing() throws Exception {
    var answer =
        helper.whileOneWaits(
            HOLD,
            () -> save(SUBJECT, BODY, 0),
            () -> helper.asAdministrator("DELETE FROM core.session"));
    assertRefused(answer, 401, "not-signed-in");
    assertThat(stored()).isEmpty();
    assertThat(entries()).isEmpty();
  }

  @Test
  void whoeverElseIsSignedInNowDoesNotChangeThem() {
    var form = form(SUBJECT, BODY, 0);
    form.put("pressedBy", "other.invented@clinic.example");
    assertRefused(postIn(superAdmin, ALL, form), 404, "not-found");
    assertThat(stored()).isEmpty();
  }

  /** Everything at once, for the preview and for saving. */
  @Test
  void wordsThatCannotBeUsedAreRefused() {
    var body = BODY.replace("If you didn't", "See www.evil.example. If you didn't") + "\n{PHONE}";
    for (var answer : List.of(preview(INVITATION, "<b>Hi</b>", body), save("<b>Hi</b>", body, 0))) {
      assertRefused(answer, 422, "email-words-wrong");
      assertThat(answer.jsonPath().getList("wrong.problem", String.class))
          .containsExactly("ANGLE_BRACKET", "FIELD_NOT_FOR_READERS", "WEB_ADDRESS");
      answer
          .then()
          .body("wrong[0].part", equalTo("SUBJECT"))
          .body("wrong[1].what", equalTo("PHONE"))
          .body("wrong[2].what", containsString("evil"));
    }
    assertThat(stored()).isEmpty();
    assertThat(entries()).isEmpty();
  }

  /** FR-9: whatever is written around them. */
  @Test
  void theEmailToAnOldPracticeKeepsWhatWasAgreed() {
    var standard = shown("REQUEST");
    var body = standard.get("standardBody").toString();
    for (var sentence : (List<?>) standard.get("sentences")) {
      var answer =
          preview(
              "REQUEST",
              standard.get("standardSubject").toString(),
              body.replace("" + sentence, ""));
      assertRefused(answer, 422, "email-words-wrong");
      assertThat(answer.jsonPath().getList("wrong.what")).contains(sentence);
    }
    // Its own address may stand there also when a line ends elsewhere.
    preview(
            "REQUEST",
            "Records",
            body.replace("Go to filesacross.com and type", "Go to\nfilesacross.com and\ntype"))
        .then()
        .statusCode(200)
        .body("body", containsString("Go to\nfilesacross.com and\ntype"));
    assertRefused(preview("REQUEST", "{URGENT}", body), 422, "email-words-wrong");
    preview("REQUEST", "Records for {PRACTICE_NAME}", body.replace("Hello,", "**Good day**"))
        .then()
        .statusCode(200)
        .body("body", containsString("**Good day**"));
  }

  /** The program says how it stands, once, and everything around it can be other words. */
  @Test
  void theReminderKeepsHowItStands() {
    var standard = shown("REQUEST_REMINDER");
    var body = standard.get("standardBody").toString();
    assertThat((List<?>) standard.get("sentences"))
        .map(Object::toString)
        .containsExactly(
            "**If you charge a fee, the patient pays it, not us.**",
            "Not sure this is genuine? Go to filesacross.com and type {REFERENCE}, or phone us on"
                + " {PHONE}. You can check that number on our website.");
    for (var sentence : (List<?>) standard.get("sentences")) {
      assertRefused(
          preview("REQUEST_REMINDER", "Again", body.replace("" + sentence, "")),
          422,
          "email-words-wrong");
    }
    for (var wrong : List.of(body.replace("{SO_FAR}", ""), body + "\n\n{SO_FAR}")) {
      var answer = preview("REQUEST_REMINDER", "Again", wrong);
      assertRefused(answer, 422, "email-words-wrong");
      assertThat(
              answer.jsonPath().getList("wrong.findAll { it.problem == 'SECRET_NOT_ONCE' }.what"))
          .hasSize(1)
          .first()
          .asString()
          .contains("SO_FAR");
    }
    assertRefused(preview("REQUEST_REMINDER", "{SO_FAR}", body), 422, "email-words-wrong");
    preview("REQUEST_REMINDER", "Again", body.replace("Hello,", "Good day,"))
        .then()
        .statusCode(200)
        .body("body", containsString("it hasn't been opened yet"));
  }

  /** By hand, so that none of them can vanish from the file. */
  @Test
  void theEmailWithAFormKeepsWhatProtectsWhoeverGetsIt() {
    var standard = shown("FORM_TO_SIGN");
    assertThat(standard.get("sentences"))
        .isEqualTo(
            List.of(
                "Please never email a copy of an ID to us.",
                "Not sure this is genuine? Phone us on {PHONE}. If you didn't expect this email,"
                    + " please ignore it."));
    var body = standard.get("standardBody").toString();
    for (var wrong : List.of("{REFERENCE}", "{LINK}", "{BUSINESS_NAME}")) {
      assertRefused(
          preview("FORM_TO_SIGN", "A form", body + "\n" + wrong), 422, "email-words-wrong");
    }
  }

  /**
   * A practice can switch the sentence about USB sticks off, so the Super Admin can't take its
   * place out of the email, and words that need it to be there are refused.
   */
  @Test
  void theEmailToAnOldPracticeKeepsThePlaceForUsbSticks() {
    var body = shown("REQUEST").get("standardBody").toString();
    preview("REQUEST", "Records", body)
        .then()
        .statusCode(200)
        .body(
            "body",
            containsString(
                "Please don't post a USB stick. For security reasons we can't use them. You"));
    var without = preview("REQUEST", "Records", body.replace("{USB}", ""));
    assertRefused(without, 422, "email-words-wrong");
    assertThat(without.jsonPath().getString("wrong[0].problem")).isEqualTo("FIELD_MISSING");
    assertThat(without.jsonPath().getString("wrong[0].what")).contains("USB");
    // Both can be empty at once.
    assertRefused(preview("REQUEST", "{URGENT}{USB}", body), 422, "email-words-wrong");
  }

  @Test
  void aBodyThatSaysTooLittleOrTooMuchIsRefused() {
    for (var missing : List.of("template", "subject", "body", "seenVersion", "pressedBy")) {
      var form = form(SUBJECT, BODY, 0);
      form.remove(missing);
      assertRefused(postIn(superAdmin, ALL, form), 400, "bad-request");
    }
    var both = form(SUBJECT, BODY, 0);
    both.put("standard", true);
    assertRefused(postIn(superAdmin, ALL, both), 400, "bad-request");
    var unknown = form(SUBJECT, BODY, 0);
    unknown.put("template", "INVENTED");
    assertRefused(postIn(superAdmin, ALL, unknown), 400, "bad-request");
    assertThat(stored()).isEmpty();
  }

  /** Practices have the words of FilesAcross, and don't even see them here. */
  @ParameterizedTest
  @ValueSource(strings = {"PRACTICE_ADMIN", "STAFF"})
  void nobodyInAPracticeReachesThem(String role) {
    var session = practices.sessionOf(practices.person(both.one(), role));
    assertRefused(getIn(session, ALL), 403, "not-allowed");
    assertRefused(postIn(session, ALL, form(SUBJECT, BODY, 0)), 403, "not-allowed");
    assertRefused(
        postIn(
            session,
            ALL + "/preview",
            Map.of("template", INVITATION, "subject", SUBJECT, "body", BODY)),
        403,
        "not-allowed");
    assertRefused(
        postIn(session, ALL + "/history", Map.of("template", INVITATION)), 403, "not-allowed");
    assertThat(stored()).isEmpty();
  }

  /** A later release can need another field or sentence. No email leaves without it. */
  @Test
  void storedWordsThatDoNotFitAnyMoreAreNotUsed() {
    helper.asAdministrator(
        """
        INSERT INTO core.email_wording (template, version, subject, body, made_by, made_at)
        SELECT 'INVITATION', 1, 'Old words', 'Come in: {LINK}', id, now() FROM core.person LIMIT 1\
        """);
    assertThat(shown(INVITATION))
        .containsEntry("fits", false)
        .containsEntry("standard", true)
        .containsEntry("version", 1)
        .containsEntry("subject", "Your invitation to FilesAcross");
    invite(GUEST);
    worker.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(
            email -> assertThat(email.subject()).isEqualTo("Your invitation to FilesAcross"));
    save(SUBJECT, BODY, 1).then().statusCode(200).body("fits", equalTo(true));
  }
}
