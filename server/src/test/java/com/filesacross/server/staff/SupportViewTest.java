package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.STAFF_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.on;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.files.FileVault;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.RemovalWork;
import com.filesacross.core.files.ScanWork;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.History;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.server.testing.AuthenticatorApp;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.Disposal;
import com.filesacross.transfers.requests.RequestEvent;
import com.filesacross.transfers.requests.Status;
import com.filesacross.transfers.requests.SupportEmail;
import com.filesacross.transfers.requests.SupportProblem;
import com.filesacross.transfers.requests.SupportProblems;
import com.filesacross.transfers.requests.SupportView.SupportFileState;
import com.filesacross.transfers.requests.SupportView.SupportRefusal;
import com.filesacross.transfers.requests.SupportViews;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** FR-31: the Super Admin finds out why a Request is stuck, and each opening is written down. */
@ServerTest
class SupportViewTest {

  private static final String SEARCH = "/api/staff/support/search";
  private static final String PROBLEMS = "/api/staff/support/problems";
  private static final String LOG = "/api/staff/support/openings";

  @Inject SignInHelper helper;
  @Inject TwoPractices practices;
  @Inject TestClock clock;
  @Inject SupportViews views;
  @Inject SupportProblems problems;
  @Inject Transactions transactions;
  @Inject FileVault vault;

  private Both both;
  private Practice one;
  private AuthenticatorApp app;
  private String token;
  private UUID request;

  @BeforeEach
  void twoPracticesAndTheSuperAdmin() {
    helper.startEmpty();
    app = helper.account();
    token = helper.signedIn(app);
    both = practices.add();
    one = both.one();
    request = one.request();
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private static String pathOf(UUID request) {
    return "/api/staff/support/requests/%s/openings".formatted(request);
  }

  private Response open(UUID request) {
    return postIn(token, pathOf(request), "");
  }

  private JsonPath opened(UUID request) {
    var answer = open(request);
    answer.then().statusCode(200).header("Cache-Control", equalTo("no-store"));
    return answer.jsonPath();
  }

  private JsonPath search(Map<String, ?> question) {
    var answer = postIn(token, SEARCH, question);
    answer.then().statusCode(200).header("Cache-Control", equalTo("no-store"));
    return answer.jsonPath();
  }

  private String referenceOf(UUID request) {
    return helper
        .asAdministrator(
            "SELECT reference FROM transfers.request WHERE id = '%s'".formatted(request))
        .getFirst();
  }

  /** Behind the back of every rule that only the steps of the product keep. */
  private void set(String sql) {
    helper.asAdministrator(
        "SET session_replication_role = replica; %s; SET session_replication_role = DEFAULT"
            .formatted(fill(sql)));
  }

  private String fill(String sql) {
    return sql.replace("{request}", request.toString())
        .replace("{pack}", one.signingPack().toString())
        .replace("{delivery}", one.delivery().toString())
        .replace("{file}", one.upload().toString())
        .replace("{link}", one.link().toString())
        .replace("{practice}", one.id().toString())
        .replace("{now}", clock.instant().toString());
  }

  // SEARCH

  @ParameterizedTest
  @ValueSource(strings = {"%s", " %s ", "lower", "space", "nothing"})
  void aReferenceIsFoundHoweverItIsTyped(String way) {
    var reference = referenceOf(request);
    var typed =
        switch (way) {
          case "lower" -> reference.toLowerCase(Locale.ROOT);
          case "space" -> reference.replace("-", " ");
          case "nothing" -> reference.replace("-", "");
          default -> way.formatted(reference);
        };
    var found = search(Map.of("reference", typed));
    assertThat(found.getList("requests.reference")).containsExactly(reference);
    assertThat(found.getString("requests[0].id")).isEqualTo(request.toString());
    assertThat(found.getString("requests[0].newPractice")).isEqualTo(one.name());
    assertThat(found.getString("requests[0].oldPractice"))
        .isEqualTo("Shared Invention " + one.directoryEntry());
    assertThat(found.getString("requests[0].status")).isEqualTo("WAITING_FOR_SIGNATURE");
    assertThat(Instant.parse(found.getString("requests[0].since"))).isEqualTo(clock.instant());
    assertThat(Instant.parse(found.getString("requests[0].madeAt"))).isEqualTo(clock.instant());
    assertThat(found.getBoolean("more")).isFalse();
    // Exactly these, so that nothing about the Patient can join them without anybody noticing.
    assertThat(found.getMap("requests[0]").keySet())
        .asString()
        .contains("id", "reference", "newPractice", "oldPractice", "status", "since", "madeAt")
        .doesNotContainIgnoringCase("patient", "birth", "name\"");
    assertThat(found.getMap("requests[0]").size()).isLessThanOrEqualTo(8);
    assertThat(openings()).isZero();
  }

  @ParameterizedTest
  @ValueSource(strings = {"QQQ-QQQ", "", "   ", "'; --", "Invented Patient", "%"})
  void whatFitsNothingFindsNothing(String typed) {
    assertThat(search(Map.of("reference", typed)).getList("requests")).isEmpty();
  }

  /** The newest first, and each exactly once, also when several were made at the same moment. */
  @Test
  void thePracticeIsFoundInParts() {
    set(
        """
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id)
        SELECT gen_random_uuid(), r.pack_id, gen_random_uuid(),
          '22' || substr('23456789CDFGHJKMNPQRTVWXY', 1 + n / 25, 1) || '-22'
            || substr('23456789CDFGHJKMNPQRTVWXY', 1 + n % 25, 1),
          r.status, r.status_since, r.created_at - (n / 3) * interval '1 hour', r.practice_id
        FROM transfers.request r, generate_series(1, 119) n WHERE r.id = '{request}'\
        """);
    var expected =
        helper.asAdministrator(
            fill(
                "SELECT id FROM transfers.request WHERE practice_id = '{practice}'"
                    + " ORDER BY created_at DESC, id DESC"));
    var seen = new ArrayList<String>();
    var question = new TreeMap<String, Object>(Map.of("practice", one.id()));
    for (var part : List.of(50, 50, 20)) {
      var found = search(question);
      List<String> ids = found.getList("requests.id");
      assertThat(ids).hasSize(part);
      assertThat(found.getBoolean("more")).isEqualTo(part == 50);
      seen.addAll(ids);
      question.put("before", ids.getLast());
      question.put("beforeMadeAt", found.getList("requests.madeAt").getLast());
    }
    assertThat(seen).isEqualTo(expected).hasSize(120).doesNotHaveDuplicates();
    assertThat(search(question).getList("requests")).isEmpty();
  }

  @Test
  void twoPracticesWithTheSameNameStayApart() {
    helper.asAdministrator("UPDATE core.practice SET name = 'Twice Medical Invented'");
    assertThat(search(Map.of("practice", one.id())).getList("requests.id"))
        .containsExactly(request.toString());
    assertThat(search(Map.of("practice", both.other().id())).getList("requests.id"))
        .containsExactly(both.other().request().toString());
    assertThat(search(Map.of("practice", UUID.randomUUID())).getList("requests")).isEmpty();
  }

  /** What a visitor wrote as the name of an Old Practice are the words of a stranger. */
  @Test
  void anOldPracticeThatOnlyAVisitorTypedIsNotShown() {
    helper.asAdministrator(
        "UPDATE transfers.typed_recipient SET name = '%s'".formatted(remember("Typed Strangely")));
    set(
        "UPDATE transfers.request SET status = 'NEW_FROM_WEBSITE', entry_id = NULL, typed_id ="
            + " (SELECT id FROM transfers.typed_recipient WHERE pack_id = '{pack}')"
            + " WHERE id = '{request}'");
    for (var answer :
        List.of(
            postIn(token, SEARCH, Map.of("practice", one.id())),
            postIn(token, SEARCH, Map.of("reference", referenceOf(request))),
            open(request))) {
      answer.then().statusCode(200);
      assertThat(answer.asString())
          .contains(one.name(), "NEW_FROM_WEBSITE", "\"oldPractice\":null")
          .doesNotContain("Typed Strangely");
    }
  }

  @Test
  void aSearchThatAsksForBothOrNeitherIsRefused() {
    var id = one.id().toString();
    for (var body :
        List.of(
            Map.of(),
            Map.of("reference", "QQQ-QQQ", "practice", id),
            Map.of("practice", id, "before", id),
            Map.of("practice", id, "beforeMadeAt", clock.instant().toString()),
            Map.of(
                "reference",
                "QQQ-QQQ",
                "before",
                id,
                "beforeMadeAt",
                clock.instant().toString()))) {
      postIn(token, SEARCH, body).then().statusCode(400).body("code", equalTo("bad-request"));
    }
  }

  // OPEN

  /** Every state of an email and of a file, and nothing but what is named here. */
  @Test
  void theWholeRequestIsShown() {
    set(
        "UPDATE transfers.request SET status = 'OPENED', sent_to = 'a@old.example', sent_mark ="
            + " gen_random_uuid() WHERE id = '{request}'");
    helper.asAdministrator("DELETE FROM core.email WHERE template <> 'INVITATION'");
    var moment = clock.instant();
    var emails = new ArrayList<String>();
    for (var state : EmailState.values()) {
      clock.forward(Duration.ofSeconds(1));
      addEmail("LINK_ENDS_SOON", request, state, clock.instant());
      emails.addFirst("LINK_ENDS_SOON " + state + " " + clock.instant());
    }
    addFileOfEachState(moment);

    var found = opened(request);

    assertThat(found.getString("patientName")).isEqualTo("Invented Patient " + one.signingPack());
    assertThat(found.getString("dateOfBirth")).isEqualTo("1961-04-23");
    assertThat(Instant.parse(found.getString("asOf"))).isEqualTo(clock.instant());
    assertThat(found.getBoolean("suspended")).isFalse();
    assertThat(found.getString("request.reference")).isEqualTo(referenceOf(request));
    assertThat(found.getString("request.status")).isEqualTo("OPENED");
    assertThat(found.getString("request.sentAt")).isNotNull();
    assertThat(rows(found, "emails", "email", "state", "madeAt")).isEqualTo(emails);
    assertThat(rows(found, "files", "round", "number", "state", "why"))
        .containsExactlyInAnyOrder(
            "1 null UPLOADING null",
            "1 null SCANNING null",
            "1 null CHECKING null",
            "1 null NEEDS_CONFIRMATION null",
            "1 null CLEARED null",
            "1 1 PASSED null",
            "1 2 BLOCKED null",
            "1 null REMOVING null",
            "1 null REFUSED DAMAGED",
            "null null SCANNING null");
    assertThat(found.getList("files.state", String.class))
        .containsAll(Arrays.stream(SupportFileState.values()).map(Enum::name).toList());
    assertThat(found.getMap("").keySet())
        .isSubsetOf(
            "asOf",
            "request",
            "patientName",
            "dateOfBirth",
            "closedReason",
            "notSent",
            "signBy",
            "sendBy",
            "deleteAt",
            "suspended",
            "emails",
            "moreEmails",
            "files",
            "moreFiles",
            "history",
            "moreHistory",
            "notShown");
  }

  private static List<String> rows(JsonPath found, String list, String... fields) {
    return found.<Map<String, Object>>getList(list).stream()
        .map(row -> String.join(" ", Arrays.stream(fields).map(f -> text(row.get(f))).toList()))
        .toList();
  }

  private static String text(Object value) {
    return String.valueOf(value);
  }

  private void addFileOfEachState(Instant moment) {
    var number = 0;
    for (var state :
        List.of(
            "SCANNING",
            "CHECKING",
            "NEEDS_CONFIRMATION",
            "CLEARED",
            "PASSED",
            "BLOCKED",
            "REMOVING",
            "PAPER")) {
      var isPassed = state.equals("PASSED") || state.equals("BLOCKED");
      set(
          """
          INSERT INTO core.incoming_file (id, practice_id, purpose, subject_id, stored_name, name,
            size, modified, part_size, signed_parts, state, started_at, finished_at, etag, delete_at,
            removing_since, next_try, checking_since, next_check, compared, asked_at, passed_at,
            virus_found_at, number)
          VALUES (gen_random_uuid(), '{practice}', '%1$s', '%2$s', gen_random_uuid(), %3$s, 3, 0, 5,
            1, '%4$s', '%5$s', '%5$s', 'e', '%5$s'::timestamptz + interval '9 days', %6$s, %7$s, %8$s,
            %8$s, %9$s, %10$s, %11$s, %12$s, %13$s)\
          """
              .formatted(
                  state.equals("PAPER") ? "PAPER_FORM" : "RECORD",
                  state.equals("PAPER") ? request : one.delivery(),
                  state.equals("REMOVING") ? "NULL" : "'Invented.pdf'",
                  state.equals("BLOCKED") ? "PASSED" : state.equals("PAPER") ? "SCANNING" : state,
                  moment,
                  state.equals("REMOVING") ? "'" + moment + "'" : "NULL",
                  state.equals("REMOVING") || isPassed ? "'" + moment + "'" : "NULL",
                  state.equals("CHECKING") ? "'" + moment + "'" : "NULL",
                  isPassed || state.equals("CLEARED")
                      ? "'MATCHED'"
                      : state.equals("NEEDS_CONFIRMATION") ? "'DIFFERENT'" : "NULL",
                  state.equals("NEEDS_CONFIRMATION") ? "'" + moment + "'" : "NULL",
                  isPassed ? "'" + moment + "'" : "NULL",
                  state.equals("BLOCKED") ? "'" + moment + "'" : "NULL",
                  isPassed ? String.valueOf(++number) : "NULL"));
    }
  }

  /** As the product writes one about a Request or a part of it. */
  private UUID addEmail(String template, UUID about, EmailState state, Instant madeAt) {
    var id = Ids.next(madeAt);
    var stored =
        switch (state) {
          case NOT_SENT, TRYING_AGAIN -> "WAITING";
          case FAILED -> "FAILED";
          default -> "SENT";
        };
    var isReported = stored.equals("SENT") && state != EmailState.SENT;
    var isCode = template.equals("UPLOAD_CODE");
    var hasLink = List.of("REQUEST", "REQUEST_REMINDER", "FORM_TO_SIGN").contains(template);
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        INSERT INTO core.email (id, practice_id, template, about_id, access_code_id, grant_id, state,
          try_failed, report, message_id, subject, body, recipient, sender_name, reply_to,
          valid_until, due_at)
        VALUES ('%s', '%s', '%s', %s, %s, %s, '%s', %s, %s, %s, %s, %s, %s, '%s', '%s');
        SET session_replication_role = DEFAULT\
        """
            .formatted(
                id,
                one.id(),
                template,
                isCode ? "NULL" : "'" + about + "'",
                isCode ? "'" + about + "'" : "NULL",
                hasLink ? "'" + one.link() + "'" : "NULL",
                stored,
                state == EmailState.TRYING_AGAIN,
                isReported ? "'" + state + "'" : "NULL",
                stored.equals("SENT") ? "'message-" + id + "'" : "NULL",
                stored.equals("WAITING") ? "'Invented subject'" : "NULL",
                stored.equals("WAITING") ? "'Invented body'" : "NULL",
                stored.equals("WAITING") && template.equals("REQUEST")
                    ? "'a@old.example', 'Invented', 'b@clinic.example'"
                    : "NULL, NULL, NULL",
                clock.instant().plus(Duration.ofDays(9)),
                madeAt));
    return id;
  }

  /** Java and the database say the same about every email. */
  @Test
  void theStateOfAnEmailIsTheOneOfEverywhereElse() {
    for (var state : EmailState.values()) {
      addEmail("LINK_ENDS_SOON", request, state, clock.instant());
    }
    assertThat(
            helper.asAdministrator(
                fill(
                    "SELECT email_id || ' ' || email_state"
                        + " FROM transfers.support_emails_about('{request}') ORDER BY 1")))
        .hasSizeGreaterThanOrEqualTo(EmailState.values().length)
        .isEqualTo(
            helper.asAdministrator(
                """
                SELECT e.id || ' ' || (%s) FROM core.email e WHERE e.practice_id = '%s'
                  AND e.template NOT IN ('INVITATION', 'REPLY_INBOX_CODE') ORDER BY 1\
                """
                    .formatted(EmailState.SQL, one.id())));
  }

  /** What the product gives each email as its subject, and whoever adds one must say it here. */
  private UUID aboutOf(SupportEmail email) {
    return switch (email) {
      case REQUEST -> Subject.request(request).id();
      case REQUEST_REMINDER -> Subject.reminder(reminder()).id();
      case REQUEST_ENDED -> Subject.endedRequest(request).id();
      case REQUEST_ENDS_SOON -> Subject.endingRequest(request).id();
      case LINK_ENDS_SOON -> Subject.endingLink(request).id();
      case REQUEST_ANSWERED -> Subject.answer(one.answer()).id();
      case FILES_NEED_ANSWER -> Subject.filesToAnswer(request).id();
      case FILES_NOT_ACCEPTED -> Subject.refusedFiles(request).id();
      case FILES_DELETED -> Subject.deletedFiles(request).id();
      case FILES_GONE -> Subject.goneFiles(request).id();
      case CHECK_DELAYED -> Subject.delayedCheck(request).id();
      case CHECK_DELAYED_FOR_PRACTICE -> Subject.delayedCheckForPractice(request).id();
      case SENDING_RECEIPT -> Subject.sentFiles(one.delivery(), true).id();
      case SENDING_RECEIPT_INCOMPLETE -> Subject.sentFiles(one.delivery(), false).id();
      case UPLOAD_CODE -> addCode();
      case FORM_TO_SIGN -> Subject.formToSign(one.signingPack()).id();
      case PAGE_FORM_SIGNED -> Subject.pageFormSigned(one.signingPack()).id();
      case RECORD_ARRIVED -> Subject.arrivedFiles(one.delivery()).id();
      case DELIVERY_RECEIPT -> Subject.confirmedFiles(one.delivery()).id();
      case DELIVERY_RECEIPT_COPY -> Subject.confirmedFilesForPractice(one.delivery()).id();
      case FILES_DELETED_SOON -> Subject.endingFiles(one.delivery()).id();
    };
  }

  private UUID reminder() {
    return UUID.fromString(
        helper
            .asAdministrator(
                fill("SELECT id FROM transfers.request_reminder WHERE request_id = '{request}'"))
            .getFirst());
  }

  /** The Request, its form, what was sent for it, a reminder, an answer or a code. */
  @Test
  void everyEmailAboutTheRequestIsShown() {
    helper.asAdministrator("DELETE FROM core.email WHERE template <> 'INVITATION'");
    // Each time that files were sent has one receipt, whole or not.
    var second = UUID.randomUUID();
    set(
        "UPDATE transfers.delivery SET "
            + SENT
            + "sent_at = '{now}' WHERE id = '{delivery}'; INSERT INTO transfers.delivery (id,"
            + " request_id, round, made_at, practice_id) VALUES ('"
            + second
            + "', '{request}', 2, '{now}', '{practice}')");
    var expected = new ArrayList<String>();
    for (var email : SupportEmail.values()) {
      clock.forward(Duration.ofSeconds(1));
      var about = email == SupportEmail.SENDING_RECEIPT_INCOMPLETE ? second : aboutOf(email);
      addEmail(email.name(), about, EmailState.DELIVERED, clock.instant());
      expected.addFirst(email.name());
    }
    assertThat(opened(request).getList("emails.email")).isEqualTo(expected);
    assertThat(opened(both.other().request()).getList("emails")).isEmpty();
  }

  /** It comes back after a release that knows more emails than this one. */
  @Test
  void anUnknownEmailIsShownWithoutAName() {
    var rules =
        helper.asAdministrator(
            "SELECT format('%I CHECK %s', conname, substr(pg_get_constraintdef(oid), 7))"
                + " FROM pg_constraint WHERE conrelid = 'core.email'::regclass AND contype = 'c'"
                + " AND pg_get_constraintdef(oid) LIKE '%template%'");
    assertThat(rules).isNotEmpty();
    helper.asAdministrator("DELETE FROM core.email WHERE template <> 'INVITATION'");
    addEmail("RECORD_ARRIVED", one.delivery(), EmailState.DELIVERED, clock.instant());
    for (var rule : rules) {
      helper.asAdministrator("ALTER TABLE core.email DROP CONSTRAINT " + rule.split(" ")[0]);
    }
    try {
      set("UPDATE core.email SET template = 'ONLY_LATER' WHERE template = 'RECORD_ARRIVED'");
      var answer = open(request);
      assertThat(answer.jsonPath().getList("emails.state")).containsExactly("DELIVERED");
      assertThat(answer.asString()).doesNotContain("ONLY_LATER");
      assertThat(problemsNow()).isEmpty();
    } finally {
      helper.asAdministrator("DELETE FROM core.email WHERE template = 'ONLY_LATER'");
      for (var rule : rules) {
        helper.asAdministrator("ALTER TABLE core.email ADD CONSTRAINT " + rule);
      }
    }
  }

  /** At most the newest 200 of each. */
  @Test
  void onlyTheNewestEmailsAndFilesAreShownAndThePageSaysSo() {
    set(
        """
        INSERT INTO core.email (id, practice_id, template, about_id, state, message_id, valid_until,
          due_at)
        SELECT gen_random_uuid(), '{practice}', 'REQUEST_ENDS_SOON', '{request}', 'SENT', 'm' || n,
          '{now}', '{now}'::timestamptz - n * interval '1 min' FROM generate_series(1, 201) n;
        INSERT INTO core.refused_file (id, subject_id, size, why, refused_at, practice_id)
        SELECT gen_random_uuid(), '{delivery}', n, 'OTHER_PERSON',
          '{now}'::timestamptz + n * interval '1 min', '{practice}' FROM generate_series(1, 201) n\
        """);
    var found = opened(request);
    assertThat(found.getList("emails")).hasSize(200);
    assertThat(found.getBoolean("moreEmails")).isTrue();
    assertThat(found.getList("files")).hasSize(200);
    assertThat(found.getBoolean("moreFiles")).isTrue();
    assertThat(found.getInt("files[0].size")).isEqualTo(201);
    assertThat(found.getInt("files[199].size")).isEqualTo(2);
  }

  private UUID addCode() {
    var code = UUID.randomUUID();
    set(
        """
        INSERT INTO core.access_code (id, purpose, grant_id, code_hash, key_version, made_at,
          expires_at, practice_id)
        VALUES ('%s', 'OPEN_LINK', '{link}', sha256('invented'), 1, '{now}',
          '{now}'::timestamptz + interval '10 min', '{practice}')\
        """
            .formatted(code));
    return code;
  }

  /** Its entry is there, says who, when and which, and nobody in the practice sees anything. */
  @Test
  void eachOpeningIsWrittenOnlyInTheLogOfTheSuperAdmin() {
    var viewed =
        helper.asAdministrator("SELECT to_jsonb(o)::text FROM transfers.request_opening o");
    open(request).then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    open(request).then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    open(both.other().request()).then().statusCode(200);

    assertThat(
            helper.asAdministrator(
                """
                SELECT concat_ws(' ', actor_kind, p.role, subject_id, details, h.practice_id)
                FROM core.history h JOIN core.person p ON p.id = actor_id
                WHERE type = 'SUPPORT_REQUEST_OPENED' ORDER BY happened_at\
                """))
        .containsExactly(
            "PERSON SUPER_ADMIN %s {\"PRACTICE\": \"%s\"}".formatted(request, one.id()),
            "PERSON SUPER_ADMIN %s {\"PRACTICE\": \"%s\"}".formatted(request, one.id()),
            "PERSON SUPER_ADMIN %s {\"PRACTICE\": \"%s\"}"
                .formatted(both.other().request(), both.other().id()));
    assertThat(helper.asAdministrator("SELECT to_jsonb(o)::text FROM transfers.request_opening o"))
        .isEqualTo(viewed);
    // Nor does the page of the practice say anything about it.
    practices.checkCompletely(one, "0255501199");
    var viewedBy =
        getIn(
            practices.sessionOf(one, "PRACTICE_ADMIN", null),
            "/api/staff/practices/%s/requests/%s/viewed-by".formatted(one.id(), request));
    viewedBy.then().statusCode(200);
    var superAdminId =
        helper.asAdministrator("SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'").getFirst();
    assertThat(viewedBy.asString())
        .doesNotContain("SUPPORT", "FILESACROSS", superAdminId, SignInHelper.EMAIL);
    // Nor the list of the times when somebody helped a practice.
    assertThat(getIn(token, "/api/staff/practice-help/history").asString())
        .doesNotContain(request.toString(), "SUPPORT_REQUEST_OPENED", one.id().toString());
    var staff = practices.person(one, "STAFF");
    var ofPractice =
        postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/requests/%s/open".formatted(one.id(), request),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    ofPractice.then().statusCode(200);
    assertThat(ofPractice.asString()).doesNotContain("SUPPORT");

    var log = getIn(token, LOG);
    log.then().statusCode(200).header("Cache-Control", equalTo("no-store"));
    assertThat(rows(log.jsonPath(), "openings", "practice", "reference", "at"))
        .containsExactly(
            "%s %s %s".formatted(both.other().name(), referenceOf(both.other().request()), "")
                + clock.instant(),
            "%s %s %s"
                .formatted(
                    one.name(), referenceOf(request), clock.instant().minus(Duration.ofMinutes(1))),
            "%s %s %s"
                .formatted(
                    one.name(),
                    referenceOf(request),
                    clock.instant().minus(Duration.ofMinutes(2))));
    assertThat(log.asString()).doesNotContain("Invented Patient", "1961", request.toString());
  }

  private long openings() {
    return Long.parseLong(
        helper
            .asAdministrator(
                "SELECT count(*) FROM core.history WHERE type = 'SUPPORT_REQUEST_OPENED'")
            .getFirst());
  }

  @Test
  void theLogIsShownInParts() {
    helper.asAdministrator(
        """
        INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details)
        SELECT gen_random_uuid(), 'SUPPORT_REQUEST_OPENED', '%s'::timestamptz - (n / 3) * interval '1 h',
          'PERSON', (SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'), '%s',
          '{"PRACTICE": "%s"}' FROM generate_series(1, 205) n\
        """
            .formatted(clock.instant(), request, one.id()));
    var expected =
        helper.asAdministrator(
            "SELECT id FROM core.history WHERE type = 'SUPPORT_REQUEST_OPENED'"
                + " ORDER BY happened_at DESC, id DESC");
    var seen = new ArrayList<String>();
    for (var part : List.of(100, 100, 5)) {
      var found = getIn(token, LOG + (seen.isEmpty() ? "" : "?before=" + seen.getLast()));
      found.then().statusCode(200).body("more", equalTo(part == 100));
      List<String> ids = found.jsonPath().getList("openings.id");
      assertThat(ids).hasSize(part);
      seen.addAll(ids);
    }
    assertThat(seen).isEqualTo(expected);
    // Nothing else of the History can be asked for with its ID.
    getIn(token, LOG + "?before=" + one.historyEntry())
        .then()
        .statusCode(200)
        .body("openings.size()", equalTo(0));
  }

  /** A removed person has no name any more, and the page must not say "deleted" of both. */
  @Test
  void theLogSaysWhenWhoeverOpenedItIsGone() {
    open(request).then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    helper.asAdministrator(
        """
        INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details)
        VALUES (gen_random_uuid(), 'SUPPORT_REQUEST_OPENED', '%s', 'PERSON', gen_random_uuid(),
          gen_random_uuid(), '{"PRACTICE": "%s"}')\
        """
            .formatted(clock.instant(), one.id()));
    var log = getIn(token, LOG).jsonPath();
    List<Boolean> removed = log.getList("openings.byRemoved");
    assertThat(removed).containsExactly(true, false);
    assertThat(log.getString("openings[0].by")).isNull();
    assertThat(log.getString("openings[0].reference")).isNull();
    assertThat(log.getString("openings[1].reference")).isEqualTo(referenceOf(request));
  }

  @Test
  void aRequestThatIsNotThereIsNotFoundAndNothingIsWritten() {
    open(UUID.randomUUID()).then().statusCode(404).body("code", equalTo("not-found"));
    open(one.signingPack()).then().statusCode(404).body("code", equalTo("not-found"));
    postIn(token, "/api/staff/support/requests/invented/openings", "").then().statusCode(404);
    assertThat(openings()).isZero();
  }

  /** LOG_FAILS. */
  @Test
  void whenTheEntryCannotBeWrittenNothingIsShown() {
    helper.asAdministrator(
        "ALTER TABLE core.history ADD CONSTRAINT full_disk CHECK (type <> 'SUPPORT_REQUEST_OPENED')"
            + " NOT VALID");
    try {
      var answer = open(request);
      assertThat(answer.statusCode()).isIn(500, 503);
      assertThat(answer.asString())
          .doesNotContain("Invented Patient", "1961", referenceOf(request), one.name());
    } finally {
      helper.asAdministrator("ALTER TABLE core.history DROP CONSTRAINT full_disk");
    }
    assertThat(openings()).isZero();
  }

  /** Also when the commit itself fails, after all of it was read. */
  @Test
  void withoutACommitNobodySeesTheRequest() {
    helper.asAdministrator(
        """
        CREATE FUNCTION core.fail_here() RETURNS trigger LANGUAGE plpgsql
        AS $$ BEGIN RAISE EXCEPTION 'An invented failure'; END $$;
        CREATE CONSTRAINT TRIGGER fail_here AFTER INSERT ON core.history
        DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
        WHEN (NEW.type = 'SUPPORT_REQUEST_OPENED') EXECUTE FUNCTION core.fail_here()\
        """);
    try {
      var answer = open(request);
      assertThat(answer.statusCode()).isGreaterThanOrEqualTo(500);
      assertThat(answer.asString())
          .doesNotContain("Invented Patient", "1961", referenceOf(request), one.name());
    } finally {
      helper.asAdministrator(
          "DROP TRIGGER fail_here ON core.history; DROP FUNCTION core.fail_here()");
    }
    assertThat(openings()).isZero();
  }

  /** The door had let them in, and then the session ended while the entry waited. */
  @Test
  void whoeverWasSignedOutMeanwhileSeesNothing() throws Exception {
    var answer =
        helper.whileOneWaits(
            "LOCK TABLE core.history IN SHARE MODE",
            () -> open(request),
            () -> helper.asAdministrator("DELETE FROM core.session WHERE practice_id IS NULL"));
    answer.then().statusCode(404).body("code", equalTo("not-found"));
    assertThat(openings()).isZero();
  }

  /** It was there when somebody asked for it, and gone before it was read. */
  @Test
  void aRequestDeletedMeanwhileLeavesNoEntry() throws Exception {
    var answer =
        helper.whileItChanges(
            fill(
                "LOCK TABLE core.history IN SHARE MODE; SET LOCAL session_replication_role ="
                    + " replica; DELETE FROM transfers.request WHERE id = '{request}'"),
            () -> open(request));
    answer.then().statusCode(404).body("code", equalTo("not-found"));
    assertThat(openings()).isZero();
  }

  /** The session is asked again in the same transaction, after the page had let them in. */
  @Test
  void whoeverWasResetMeanwhileReadsNothing() {
    var person =
        UUID.fromString(
            helper
                .asAdministrator("SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'")
                .getFirst());
    var signedIn = SignedIn.with(person, token);
    assertThat(views.open(signedIn, request)).isPresent();
    assertThat(openings()).isEqualTo(1);
    helper.asAdministrator("DELETE FROM core.session WHERE practice_id IS NULL");
    Assertions.assertThatThrownBy(() -> views.open(signedIn, request))
        .isInstanceOf(com.filesacross.core.gate.RefusedException.class);
    assertThat(openings()).isEqualTo(1);
    open(request).then().statusCode(404).body("code", equalTo("not-found"));
  }

  /** DELETED. */
  @Test
  void theLogStaysWhenTheRequestIsDeleted() {
    practices.nothingIsSigned();
    helper.asAdministrator("DELETE FROM core.access_grant");
    var reference = referenceOf(request);
    open(request).then().statusCode(200);
    set(
        "UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'NOT_SIGNED', closed_at ="
            + " '{now}', delete_at = '{now}' WHERE id = '{request}'");
    clock.forward(Duration.ofDays(1));
    var disposal =
        new Disposal(
            new Transactions(helper.disposalDatabase()), new Gate(), new History(clock), clock);
    assertThat(disposal.delete(new Disposal.Due(request, PracticeScope.of(one.id()))))
        .isEqualTo(Disposal.Result.DELETED);

    token = helper.signedIn(app);
    var log = getIn(token, LOG);
    log.then().statusCode(200);
    assertThat(log.jsonPath().getList("openings")).hasSize(1);
    assertThat(log.jsonPath().getString("openings[0].practice")).isEqualTo(one.name());
    assertThat(log.jsonPath().getString("openings[0].reference")).isNull();
    // The Super Admin has no name, so it is the email address, as in the checks of a practice.
    assertThat(log.jsonPath().getString("openings[0].by")).isEqualTo(SignInHelper.EMAIL);
    assertThat(log.asString()).doesNotContain(reference, "Invented Patient");
    // On purpose, the ID is still in this one entry, and nowhere else.
    assertThat(helper.placesOf(request.toString())).containsExactly("core.history.subject_id");
    open(request).then().statusCode(404);
  }

  /** One that was refused is still being deleted for an hour. The sender sees it once, too. */
  @Test
  void aRefusedFileIsShownOnceAndNotWhenAnotherTookItsPlace() {
    set(
        "UPDATE core.refused_file SET id = '{file}', why = 'PASSWORD' WHERE subject_id ="
            + " '{delivery}'; "
            + FILE
            + "state = 'REMOVING', name = NULL, finished_at = '{now}', removing_since = '{now}',"
            + " next_try = '{now}'"
            + THE_FILE);
    assertThat(rows(opened(request), "files", "state", "why")).containsExactly("REFUSED PASSWORD");
    set(
        "INSERT INTO core.incoming_file (id, purpose, subject_id, stored_name, name, size, modified,"
            + " part_size, upload_id, signed_parts, started_at, delete_at, practice_id)"
            + " SELECT '{pack}', 'RECORD', subject_id, gen_random_uuid(), 'Another.pdf', 7, 0, 5,"
            + " 'another', 1, started_at, delete_at, practice_id FROM core.incoming_file"
            + THE_FILE
            + "; UPDATE core.refused_file SET replaced_by = '{pack}'");
    assertThat(rows(opened(request), "files", "state", "why")).containsExactly("UPLOADING null");
    // It counts again when that one goes.
    set(
        "UPDATE core.incoming_file SET state = 'REMOVING', name = NULL, upload_id = NULL,"
            + " cancelled_at = '{now}', removing_since = '{now}', next_try = '{now}' WHERE id ="
            + " '{pack}'");
    assertThat(rows(opened(request), "files", "state", "why"))
        .containsExactlyInAnyOrder("REMOVING null", "REFUSED PASSWORD");
  }

  /** Whether a file seemed to be about somebody else isn't said, here nor in the History. */
  @ParameterizedTest
  @EnumSource(RefusedWhy.class)
  void theReasonOfARefusalNeverSaysWhoseItIs(RefusedWhy why) {
    var expected =
        switch (why) {
          case VIRUS, PASSWORD, NOT_SCANNABLE, NOT_ACCEPTED, WRONG_KIND, DAMAGED, TOO_MUCH ->
              SupportRefusal.valueOf(why.name());
          case OTHER_PERSON, SEVERAL_PEOPLE, NOT_THEIRS -> SupportRefusal.DOES_NOT_FIT;
        };
    set("UPDATE core.refused_file SET why = '%s'".formatted(why));
    addEntry("FILES_REFUSED", request, "{\"REASON\": \"%s\"}".formatted(why));
    addEntry("FILES_RETURNED", request, "{\"REASON\": \"%s\"}".formatted(why));
    var answer = open(request);
    var found = answer.jsonPath();
    assertThat(found.getList("files.why")).contains(expected.name());
    assertThat(rows(found, "history", "event", "refused", "returned"))
        .containsExactly("FILES_RETURNED null null", "FILES_REFUSED " + expected + " null");
    assertThat(answer.asString()).doesNotContain("OTHER_PERSON", "SEVERAL_PEOPLE", "NOT_THEIRS");
  }

  /** As the job that ends it counts: later by the time that its practice was suspended. */
  @Test
  void theTimeToSignIsLaterAfterASuspension() {
    var now = clock.instant();
    set(
        "UPDATE transfers.request SET status_since = '%s', sign_by = '%s' WHERE id = '{request}'"
            .formatted(now.minus(Duration.ofDays(10)), now.plus(Duration.ofDays(1))));
    assertThat(signBy()).isEqualTo(now.plus(Duration.ofDays(1)));
    // One before it began, one within, and one that still goes on.
    for (var days : List.of(List.of(20, 9), List.of(5, 3), List.of(1, 0))) {
      set(
          "INSERT INTO core.practice_stop (id, practice_id, kind, reason, started_at, started_by,"
              + " ended_at, ended_by) VALUES (gen_random_uuid(), '{practice}', 'SUSPENDED',"
              + " 'Invented', '%s', gen_random_uuid(), %s)"
                  .formatted(
                      now.minus(Duration.ofDays(days.get(0))),
                      days.get(1) == 0
                          ? "NULL, NULL"
                          : "'"
                              + now.minus(Duration.ofDays(days.get(1)))
                              + "', gen_random_uuid()"));
    }
    assertThat(signBy()).isEqualTo(now.plus(Duration.ofDays(1 + 1 + 2 + 1)));
    var ofTheJob =
        transactions.run(
            PracticeScope.of(one.id()),
            connection -> {
              try (var question =
                  connection.prepareStatement(
                      fill(
                          "SELECT core.end_with_stops(status_since, sign_by, '{now}') FROM"
                              + " transfers.request WHERE id = '{request}'"))) {
                var answer = question.executeQuery();
                answer.next();
                return answer.getObject(1, java.time.OffsetDateTime.class).toInstant();
              }
            });
    assertThat(signBy()).isEqualTo(ofTheJob);
  }

  private Instant signBy() {
    return Instant.parse(opened(request).getString("signBy"));
  }

  /** One form can be for several Old Practices, and each has its own Request. */
  @Test
  void anotherRequestOfTheSamePackStaysOut() {
    set(
        """
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id)
        SELECT '{link}', pack_id, gen_random_uuid(), '222-22Y', status, status_since, created_at,
          practice_id FROM transfers.request WHERE id = '{request}';
        UPDATE transfers.request SET entry_id = (SELECT id FROM transfers.directory_entry
          WHERE id <> r.entry_id LIMIT 1) FROM transfers.request r
          WHERE r.id = '{request}' AND transfers.request.id = '{link}';
        INSERT INTO transfers.delivery (id, request_id, round, made_at, practice_id)
          VALUES ('{file}', '{link}', 1, '{now}', '{practice}');
        INSERT INTO core.refused_file (id, subject_id, name, size, why, refused_at, practice_id)
          VALUES (gen_random_uuid(), '{file}', 'Invented.pdf', 4711, 'VIRUS', '{now}',
            '{practice}')\
        """);
    addEmail("RECORD_ARRIVED", one.upload(), EmailState.DELIVERED, clock.instant());
    addEmail("LINK_ENDS_SOON", one.link(), EmailState.DELIVERED, clock.instant());
    addEntry("LINK_OPENED", one.link(), "{}");
    addEntry("SIGNING_OPENED", one.signingPack(), "{}");
    addEntry("LINK_LOCKED", request, "{}");

    var mine = opened(request);
    assertThat(mine.getList("history.event")).containsExactly("LINK_LOCKED", "SIGNING_OPENED");
    assertThat(mine.getList("emails.email")).doesNotContain("RECORD_ARRIVED", "LINK_ENDS_SOON");
    assertThat(mine.getList("files.size")).doesNotContain(4711);
    var theirs = opened(one.link());
    assertThat(theirs.getList("history.event")).containsExactly("SIGNING_OPENED", "LINK_OPENED");
    assertThat(theirs.getList("emails.email")).contains("RECORD_ARRIVED", "LINK_ENDS_SOON");
    assertThat(theirs.getList("files.size")).containsExactly(4711);
  }

  // What happened

  /** NOTE_DELETED: neither an entry nor anything that says that one is missing. */
  @Test
  void aDeletedNoteIsNotEvenMentioned() {
    addEntry("NOTE_DELETED", request, "{}");
    addEntry("LINK_OPENED", request, "{}");
    addEntry("ONLY_IN_A_LATER_RELEASE", request, "{}");
    var answer = open(request);
    var found = answer.jsonPath();
    assertThat(found.getList("history.event")).containsExactly("LINK_OPENED");
    assertThat(found.getInt("notShown")).isEqualTo(1);
    assertThat(answer.asString()).doesNotContain("NOTE", "LATER_RELEASE");
  }

  private void addEntry(String type, UUID subject, String details) {
    clock.forward(Duration.ofSeconds(1));
    helper.asAdministrator(
        """
        INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details,
          practice_id) VALUES (gen_random_uuid(), '%s', '%s', 'PERSON', '%s', '%s', '%s', '%s')\
        """
            .formatted(type, clock.instant(), one.practiceAdmin(), subject, details, one.id()));
  }

  /** Java and the database have the same list, so neither can change alone. */
  @Test
  void theDatabaseDecidesAboutEachKindAsJavaDoes() throws Exception {
    var of =
        Class.forName("com.filesacross.transfers.requests.SupportEvent")
            .getDeclaredMethod("of", RequestEvent.class);
    of.setAccessible(true);
    for (var event : RequestEvent.values()) {
      assertThat(helper.asAdministrator("SELECT transfers.support_decision('%s')".formatted(event)))
          .as("transfers.support_decision for %s. Replace the function in a new migration", event)
          .containsExactly(of.invoke(null, event).toString());
    }
    assertThat(helper.asAdministrator("SELECT transfers.support_decision('SIGNED_IN')"))
        .containsExactly((String) null);
    // SupportEntryTest has the kinds without details, written by hand.
    assertThat(
            Arrays.stream(RequestEvent.values())
                .filter(event ->
                    helper
                        .asAdministrator("SELECT transfers.support_decision('%s')".formatted(event))
                        .equals(List.of("HIDDEN"))))
        .containsExactly(RequestEvent.NOTE_DELETED);
  }

  /**
   * Each kind with every detail that the code knows. What the practice sees and FilesAcross doesn't
   * need never comes.
   */
  @ParameterizedTest
  @EnumSource(RequestEvent.class)
  void ofEachKindOnlyTheListedDetailsComeBack(RequestEvent event) {
    addEntry(
        event.name(),
        request,
        """
        {"STATUS": {"OLD": "SENT", "NEW": "OPENED"}, "REASON": "VIRUS", "FILES": 4, "NUMBER": 5,
         "ROUND": 6, "DAYS": 7, "WRONG_TRIES": 8, "MINUTES": 9091,
         "DEADLINE": {"OLD": "2027-01-02", "NEW": "2027-01-03"},
         "CHOICE": "NEEDS_HELP", "CHANGED": ["NAME"], "NAME": {"OLD": "qa", "NEW": "qb"},
         "PHONE": "0255501199", "SIGNER": "SOMEONE_ELSE", "METHOD": "TYPED", "DEVICE": "TABLET",
         "CHECK": "CALL", "PRIVATE_PERSON_CHECK": {"OLD": null, "NEW": "MEDICARE"},
         "FILE": "11111111-2222-4333-8444-555555555555", "VERSION": 9092}\
        """);
    var decision =
        helper
            .asAdministrator("SELECT transfers.support_decision('%s')".formatted(event))
            .getFirst();
    var answer = open(request);
    List<Map<String, Object>> history = answer.jsonPath().getList("history");
    assertThat(answer.jsonPath().getInt("notShown")).isZero();
    if (decision.equals("HIDDEN")) {
      assertThat(history).isEmpty();
      return;
    }
    assertThat(history).hasSize(1);
    var entry = new TreeMap<>(history.getFirst());
    entry.values().removeIf(Objects::isNull);
    assertThat(entry).containsEntry("event", event.name()).containsEntry("by", "STAFF");
    var allowed = new ArrayList<>(List.of("id", "event", "at", "by"));
    if (decision.equals("SHOWN")) {
      allowed.addAll(
          List.of(
              "from",
              "to",
              "refused",
              "dayBefore",
              "dayAfter",
              "files",
              "leftOut",
              "blocked",
              "reminder",
              "file",
              "round",
              "days",
              "wrongTries"));
      assertThat(entry)
          .containsEntry("from", "SENT")
          .containsEntry("to", "OPENED")
          .containsEntry("dayBefore", "2027-01-02")
          .containsEntry("dayAfter", "2027-01-03")
          .containsEntry("files", 4)
          .containsEntry("round", 6)
          .containsEntry("days", 7)
          .containsEntry("wrongTries", 8);
    }
    assertThat(entry.keySet()).isSubsetOf(allowed);
    assertThat(entry.toString())
        .doesNotContain(
            "9091",
            "9092",
            "NEEDS_HELP",
            "qa",
            "qb",
            "0255501199",
            "SOMEONE_ELSE",
            "TYPED",
            "TABLET",
            "CALL,",
            "MEDICARE",
            "11111111",
            one.practiceAdmin().toString());
  }

  /** Never which person, and a person of FilesAcross isn't called Staff. */
  @Test
  void whoDidItIsOnlyASide() {
    var superAdmin =
        helper.asAdministrator("SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'").getFirst();
    for (var actor :
        List.of(
            "'PERSON', '" + one.practiceAdmin() + "'",
            "'PERSON', '" + superAdmin + "'",
            "'SUPPORT', '" + superAdmin + "'",
            "'VISITOR', NULL",
            "'JOB', NULL",
            "'SERVER_COMMAND', NULL")) {
      clock.forward(Duration.ofSeconds(1));
      helper.asAdministrator(
          """
          INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details,
            practice_id)
          VALUES (gen_random_uuid(), 'LINK_OPENED', '%s', %s, '%s', '{}', '%s')\
          """
              .formatted(clock.instant(), actor, request, one.id()));
    }
    List<String> sides = opened(request).getList("history.by");
    assertThat(sides)
        // The command on the server never writes about a Request, so nobody is named for it.
        .containsExactly(null, "ITSELF", "VISITOR", "FILESACROSS", "FILESACROSS", "STAFF");
  }

  @Test
  void onlyTheNewestEntriesAreShownAndThePageSaysSo() {
    helper.asAdministrator(
        """
        INSERT INTO core.history (id, type, happened_at, actor_kind, subject_id, details, practice_id)
        SELECT gen_random_uuid(), 'LINK_OPENED', '%s'::timestamptz - n * interval '1 min', 'VISITOR',
          '%s', '{}', '%s' FROM generate_series(1, 501) n\
        """
            .formatted(clock.instant(), request, one.id()));
    var found = opened(request);
    assertThat(found.getList("history")).hasSize(500);
    assertThat(found.getBoolean("moreHistory")).isTrue();
    assertThat(Instant.parse(found.getString("history[0].at")))
        .isEqualTo(clock.instant().minus(Duration.ofMinutes(1)));
  }

  // PROBLEMS

  /**
   * @param set what makes it, with {since}
   * @param solve what ends it
   * @param after how long it may last. Zero for what is wrong at once
   * @param waitsWhileSuspended whether it isn't a problem while its practice is suspended
   */
  record Stuck(
      String name,
      String kind,
      String set,
      String solve,
      Duration after,
      boolean waitsWhileSuspended) {

    /** The others have another alert or none. */
    boolean hasAnAlert() {
      return !kind.equals("FORM_CHANGED")
          && !kind.equals("SENDING_LATE")
          && !name.startsWith("a closed Request");
    }

    @Override
    public String toString() {
      return name;
    }
  }

  private static final String FILE = "UPDATE core.incoming_file SET etag = 'e', ";
  private static final String THE_FILE = " WHERE id = '{file}'";
  private static final String GONE = "DELETE FROM core.incoming_file WHERE id = '{file}'";
  private static final String DELIVERY = "UPDATE transfers.delivery SET ";
  private static final String THE_DELIVERY = " WHERE id = '{delivery}'";
  private static final String SENT =
      "state = 'SENT', kind = 'FULL', sender_name = 'Invented', press = gen_random_uuid(), ";
  private static final String NOT_TRYING =
      DELIVERY + "trying = NULL, trying_since = NULL" + THE_DELIVERY;

  static Stream<Stuck> problems() {
    return Stream.of(
        new Stuck(
            "the virus scan",
            "SCAN_LATE",
            FILE + "state = 'SCANNING', finished_at = '{since}'" + THE_FILE,
            FILE + "state = 'CHECKING', checking_since = '{now}', next_check = '{now}'" + THE_FILE,
            Duration.ofMinutes(30),
            false),
        new Stuck(
            "our own check",
            "SCAN_LATE",
            FILE
                + "state = 'CHECKING', finished_at = '{since}', checking_since = '{since}',"
                + " next_check = '{since}'"
                + THE_FILE,
            FILE
                + "state = 'CLEARED', checking_since = NULL, next_check = NULL, compared ="
                + " 'MATCHED'"
                + THE_FILE,
            Duration.ofHours(1),
            false),
        new Stuck(
            "a file that isn't deleted",
            "DELETION_LATE",
            FILE
                + "state = 'REMOVING', name = NULL, finished_at = '{since}', removing_since ="
                + " '{since}', next_try = '{now}'"
                + THE_FILE,
            GONE,
            Duration.ofDays(1),
            false),
        new Stuck(
            "the first copy of a file that passed",
            "DELETION_LATE",
            FILE
                + "state = 'PASSED', finished_at = '{since}', passed_at = '{since}', number = 1,"
                + " compared = 'MATCHED', next_try = '{now}', delete_at = '{now}'::timestamptz"
                + " + interval '9 days'"
                + THE_FILE,
            FILE + "original_gone_at = '{now}', next_try = NULL" + THE_FILE,
            Duration.ofDays(1),
            false),
        new Stuck(
            "the files whose time is over",
            "DELETION_LATE",
            DELIVERY
                + SENT
                + "sent_at = '{since}'::timestamptz - interval '9 days', released_at ="
                + " '{since}'::timestamptz - interval '8 days', left_out = '{}'"
                + THE_DELIVERY
                + "; "
                + FILE
                + "state = 'PASSED', finished_at = '{since}', passed_at = '{since}', number = 1,"
                + " compared = 'MATCHED', original_gone_at = '{since}', delete_at = '{since}'"
                + THE_FILE,
            GONE,
            Duration.ofDays(1),
            true),
        new Stuck(
            "a closed Request that isn't deleted",
            "DELETION_LATE",
            "UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'EXPIRED', delete_at ="
                + " '{since}' WHERE id = '{request}'",
            "UPDATE transfers.request SET delete_at = NULL WHERE id = '{request}'",
            Duration.ofDays(3),
            false),
        new Stuck(
            "copies that can't be deleted",
            "DELETION_LATE",
            DELIVERY
                + SENT
                + "sent_at = '{since}', trying = 'REMOVAL', trying_since = '{since}'"
                + THE_DELIVERY,
            NOT_TRYING,
            Duration.ofHours(1),
            false),
        new Stuck(
            "files that nobody can open yet",
            "RELEASE_LATE",
            DELIVERY
                + SENT
                + "sent_at = '{since}', trying = 'RELEASE', trying_since = '{since}'"
                + THE_DELIVERY
                + "; DELETE FROM core.refused_file WHERE subject_id = '{delivery}'; UPDATE"
                + " transfers.request SET status = 'BEING_CHECKED' WHERE id = '{request}'; "
                + FILE
                + "state = 'CLEARED', finished_at = '{since}', compared = 'MATCHED'"
                + THE_FILE,
            NOT_TRYING,
            Duration.ofHours(1),
            false),
        changed("SIGNED_FORM", "{pack}"),
        changed("PAPER_FORM", "{request}"),
        new Stuck(
            "a receipt that isn't what it was",
            "FORM_CHANGED",
            "UPDATE core.stored_file SET changed_at = '{since}', looked_at = '{since}' WHERE id ="
                + " (SELECT file_id FROM transfers.receipt WHERE request_id = '{request}')",
            "UPDATE core.stored_file SET changed_at = NULL, looked_at = NULL",
            Duration.ZERO,
            false),
        new Stuck(
            "a Request that somebody wanted to send",
            "SENDING_LATE",
            "UPDATE transfers.request SET status = 'READY_TO_SEND', sending_at = '{since}',"
                + " sending_by = gen_random_uuid(), sending_to = 'a@old.example', sending_next ="
                + " '{since}' WHERE id = '{request}'",
            "UPDATE transfers.request SET sending_at = NULL, sending_by = NULL, sending_to = NULL,"
                + " sending_next = NULL WHERE id = '{request}'",
            Duration.ofHours(1),
            true));
  }

  private static Stuck changed(String purpose, String subject) {
    return new Stuck(
        "a changed " + purpose,
        "FORM_CHANGED",
        "UPDATE core.stored_file SET changed_at = '{since}', looked_at = '{since}' WHERE purpose ="
            + " '%s' AND subject_id = '%s'".formatted(purpose, subject),
        "UPDATE core.stored_file SET changed_at = NULL, looked_at = NULL",
        Duration.ZERO,
        false);
  }

  private List<String> problemsNow() {
    var answer = getIn(token, PROBLEMS);
    answer.then().statusCode(200).header("Cache-Control", equalTo("no-store"));
    assertThat(answer.asString()).doesNotContain("Invented Patient", "1961", "example");
    return rows(answer.jsonPath(), "problems", "request", "problem", "since");
  }

  /** One second before, at the moment and after it was solved, and while the practice waits. */
  @ParameterizedTest
  @MethodSource("problems")
  void whatIsStuckIsListedUntilItIsSolved(Stuck stuck) {
    practices.addReceipt(one);
    practices.addPaperForm(one);
    // A receipt has a file of its own.
    set(
        """
        INSERT INTO core.stored_file (id, practice_id, purpose, subject_id, stored_name, hash, size,
          state, made_at)
        SELECT '{delivery}', practice_id, 'RECEIPT', '{request}', gen_random_uuid(), hash, size, state,
          made_at FROM core.stored_file WHERE subject_id = '{pack}';
        UPDATE transfers.receipt SET file_id = '{delivery}' WHERE request_id = '{request}'\
        """);
    assertThat(problemsNow()).isEmpty();
    assertThat(alerts()).isZero();
    var isAtOnce = stuck.after().isZero();
    var since = clock.instant().minus(stuck.after()).plusSeconds(isAtOnce ? 0 : 1);
    set(stuck.set().replace("{since}", since.toString()));
    if (!isAtOnce) {
      assertThat(problemsNow()).isEmpty();
      assertThat(alerts()).isZero();
      clock.forward(Duration.ofSeconds(1));
    }
    assertThat(problemsNow()).containsExactly("%s %s %s".formatted(request, stuck.kind(), since));
    assertThat(alerts()).isEqualTo(stuck.hasAnAlert() ? 1 : 0);

    set(
        "INSERT INTO core.practice_stop (id, practice_id, kind, reason, started_at, started_by)"
            + " VALUES ('{delivery}', '{practice}', 'SUSPENDED', 'Invented', '{now}',"
            + " gen_random_uuid())");
    assertThat(problemsNow()).hasSize(stuck.waitsWhileSuspended() ? 0 : 1);
    assertThat(opened(request).getBoolean("suspended")).isTrue();
    set("DELETE FROM core.practice_stop WHERE id = '{delivery}'");

    set(stuck.solve());
    assertThat(problemsNow()).isEmpty();
    assertThat(alerts()).isZero();
  }

  /**
   * How much is late by what the jobs ask for their alerts to the Super Admin, with their own
   * times. So neither of the two can change alone.
   */
  private int alerts() {
    var now = clock.instant();
    return Integer.parseInt(
        helper
            .asAdministrator(
                """
                SELECT coalesce((SELECT sum(found_count) FROM core.count_late_files('%s', '%s', '%s')), 0)
                  + coalesce((SELECT sum(found_count) FROM transfers.count_late_releases('%s')), 0)
                  + transfers.count_late_ends('%s')\
                """
                    .formatted(
                        now.minus(Duration.ofMinutes(30)),
                        now.minus(ScanWork.CHECK_LATE),
                        now.minus(RemovalWork.TOO_LONG),
                        now.minus(Duration.ofHours(1)),
                        now.minus(Duration.ofHours(24))))
            .getFirst());
  }

  /** The product clears it when the file is right again, and the problem is gone with that. */
  @Test
  void aFormThatFitsAgainIsNoProblem() {
    set(
        "UPDATE core.stored_file SET changed_at = '{now}', looked_at = '{now}' WHERE subject_id ="
            + " '{pack}' AND purpose = 'SIGNED_FORM'");
    assertThat(problemsNow()).singleElement().asString().contains("FORM_CHANGED");
    var id =
        UUID.fromString(
            helper
                .asAdministrator(
                    fill("SELECT file_id FROM transfers.signed_form WHERE pack_id = '{pack}'"))
                .getFirst());
    transactions.run(
        PracticeScope.of(one.id()),
        connection -> {
          vault.noteFits(connection, FileVault.find(connection, id).orElseThrow());
          return null;
        });
    assertThat(problemsNow()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(EmailState.class)
  void anEmailIsAProblemOnlyWhenItNeverArrived(EmailState state) {
    moveTo("RECEIVED");
    addEmail("FILES_DELETED_SOON", one.delivery(), state, clock.instant());
    var isLost =
        EnumSet.of(
                EmailState.NOT_TRIED,
                EmailState.RETURNED,
                EmailState.NO_MAILBOX,
                EmailState.COMPLAINT,
                EmailState.FAILED)
            .contains(state);
    // Since it was written. Nobody keeps the moment of a report.
    var expected = "%s EMAIL_FAILED %s".formatted(request, clock.instant());
    clock.forward(Duration.ofMinutes(5));
    assertThat(problemsNow()).isEqualTo(isLost ? List.of(expected) : List.of());

    // It is over with a newer one of the same kind, and not with one of another kind.
    addEmail("RECORD_ARRIVED", one.delivery(), EmailState.DELIVERED, clock.instant());
    assertThat(problemsNow()).hasSize(isLost ? 1 : 0);
    addEmail("FILES_DELETED_SOON", one.delivery(), EmailState.SENT, clock.instant());
    assertThat(problemsNow()).isEmpty();
  }

  /** While which statuses somebody can still do something about it. */
  private static Set<Status> countsWhile(SupportEmail email) {
    return switch (email) {
      case REQUEST -> EnumSet.of(Status.SENT);
      case REQUEST_ENDS_SOON -> EnumSet.of(Status.READY_TO_SEND);
      case FORM_TO_SIGN -> EnumSet.of(Status.WAITING_FOR_SIGNATURE);
      case PAGE_FORM_SIGNED -> EnumSet.of(Status.NEW_FROM_WEBSITE);
      case REQUEST_ANSWERED -> EnumSet.of(Status.REFUSED, Status.CANNOT_UPLOAD);
      case REQUEST_REMINDER,
          UPLOAD_CODE,
          LINK_ENDS_SOON,
          FILES_NEED_ANSWER,
          FILES_NOT_ACCEPTED,
          FILES_DELETED,
          CHECK_DELAYED,
          CHECK_DELAYED_FOR_PRACTICE ->
          EnumSet.of(Status.SENT, Status.OPENED, Status.CANNOT_UPLOAD, Status.BEING_CHECKED);
      case FILES_GONE ->
          EnumSet.of(
              Status.SENT,
              Status.OPENED,
              Status.CANNOT_UPLOAD,
              Status.BEING_CHECKED,
              Status.CLOSED);
      case REQUEST_ENDED -> EnumSet.of(Status.CLOSED);
      case RECORD_ARRIVED, FILES_DELETED_SOON -> EnumSet.of(Status.RECEIVED, Status.NOT_COLLECTED);
      case SENDING_RECEIPT, SENDING_RECEIPT_INCOMPLETE, DELIVERY_RECEIPT, DELIVERY_RECEIPT_COPY ->
          EnumSet.of(Status.RECEIVED, Status.NOT_COLLECTED, Status.COMPLETE, Status.CLOSED);
    };
  }

  @ParameterizedTest
  @EnumSource(SupportEmail.class)
  void aLostEmailCountsOnlyWhileItMatters(SupportEmail email) {
    helper.asAdministrator("DELETE FROM core.email WHERE template <> 'INVITATION'");
    if (email != SupportEmail.REQUEST) {
      addEmail("REQUEST", request, EmailState.DELIVERED, clock.instant());
      clock.forward(Duration.ofSeconds(1));
    }
    addEmail(email.name(), aboutOf(email), EmailState.RETURNED, clock.instant());
    for (var status : Status.values()) {
      moveTo(status.name());
      assertThat(problemsNow())
          .as("%s at %s", email, status)
          .hasSize(countsWhile(email).contains(status) ? 1 : 0);
    }
  }

  /** The database has a decision about each email too. Whoever adds one replaces the function. */
  @Test
  void theDatabaseDecidesAboutEachEmailAsJavaDoes() {
    for (var template : Template.values()) {
      var isOfARequest =
          Arrays.stream(SupportEmail.values()).anyMatch(one -> one.name().equals(template.name()));
      var statuses =
          helper.asAdministrator(
              "SELECT unnest(transfers.support_statuses('%s'))".formatted(template));
      assertThat(statuses)
          .as("transfers.support_statuses for %s", template)
          .containsExactlyInAnyOrderElementsOf(
              isOfARequest
                  ? countsWhile(SupportEmail.valueOf(template.name())).stream()
                      .map(Enum::name)
                      .toList()
                  : List.of());
    }
  }

  /** Nothing can be done about the end of a Request, so it is no news after 14 days. */
  @ParameterizedTest
  @ValueSource(strings = {"COMPLETE", "CLOSED"})
  void aLostEmailOfAFinishedRequestCountsForSomeDays(String status) {
    var after = Duration.ofDays(14);
    moveTo(status);
    var id =
        addEmail(
            "DELIVERY_RECEIPT", one.delivery(), EmailState.RETURNED, clock.instant().minus(after));
    assertThat(problemsNow()).hasSize(1);
    helper.asAdministrator("DELETE FROM core.email WHERE id = '%s'".formatted(id));
    addEmail(
        "DELIVERY_RECEIPT",
        one.delivery(),
        EmailState.RETURNED,
        clock.instant().minus(after).minusSeconds(1));
    assertThat(problemsNow()).isEmpty();
    // While it goes on, it counts for as long as it takes.
    moveTo("RECEIVED");
    assertThat(problemsNow()).hasSize(1);
  }

  /** It failed once, and it still tries after an hour. One that only waits is no problem. */
  @Test
  void anEmailThatKeepsFailingIsAProblemAfterAnHour() {
    moveTo("RECEIVED");
    var since = clock.instant().minus(Duration.ofHours(1)).plusSeconds(1);
    addEmail("FILES_DELETED_SOON", one.delivery(), EmailState.NOT_SENT, since.minusSeconds(9999));
    addEmail("RECORD_ARRIVED", one.delivery(), EmailState.TRYING_AGAIN, since);
    assertThat(problemsNow()).isEmpty();
    clock.forward(Duration.ofSeconds(1));
    assertThat(problemsNow()).containsExactly("%s EMAIL_LATE %s".formatted(request, since));
    set(
        "INSERT INTO core.practice_stop (id, practice_id, kind, reason, started_at, started_by)"
            + " VALUES ('{delivery}', '{practice}', 'SUSPENDED', 'Invented', '{now}',"
            + " gen_random_uuid())");
    assertThat(problemsNow()).isEmpty();
    set(
        "DELETE FROM core.practice_stop WHERE id = '{delivery}'; UPDATE core.email SET state ="
            + " 'SENT', message_id = 'left', subject = NULL, body = NULL WHERE template ="
            + " 'RECORD_ARRIVED'");
    assertThat(problemsNow()).isEmpty();
  }

  /** What was sent for the first time is over once more was sent, and not while that is a draft. */
  @Test
  void anEmailAboutAnEarlierRoundIsNoProblem() {
    moveTo("RECEIVED");
    addEmail("SENDING_RECEIPT", one.delivery(), EmailState.RETURNED, clock.instant());
    assertThat(problemsNow()).hasSize(1);
    set("UPDATE transfers.delivery SET " + SENT + "sent_at = '{now}' WHERE id = '{delivery}'");
    set(
        "INSERT INTO transfers.delivery (id, request_id, round, made_at, practice_id)"
            + " VALUES ('{link}', '{request}', 2, '{now}', '{practice}')");
    assertThat(problemsNow()).hasSize(1);
    set("UPDATE transfers.delivery SET " + SENT + "sent_at = '{now}' WHERE id = '{link}'");
    assertThat(problemsNow()).isEmpty();
  }

  private void moveTo(String status) {
    set(
        "UPDATE transfers.request SET status = '%s', sent_to = 'a@old.example', sent_mark ="
                .formatted(status)
            + " gen_random_uuid(), status_since = '{now}', closed_reason = %s WHERE id ="
                .formatted(status.equals("CLOSED") ? "'EXPIRED'" : "NULL")
            + " '{request}'");
  }

  /** Whoever opened the Request has the email. And a later reminder can have brought the link. */
  @Test
  void theFirstEmailIsAProblemOnlyWhileNothingElseArrived() {
    addEmail("REQUEST", request, EmailState.FAILED, clock.instant());
    assertThat(problemsNow()).isEmpty();
    moveTo("SENT");
    assertThat(problemsNow()).singleElement().asString().contains("EMAIL_FAILED");
    moveTo("OPENED");
    assertThat(problemsNow()).isEmpty();
    moveTo("SENT");
    clock.forward(Duration.ofSeconds(1));
    addEmail("REQUEST_REMINDER", reminder(), EmailState.DELIVERED, clock.instant());
    assertThat(problemsNow()).isEmpty();
  }

  /** It is gone when something changed before it could leave. So nobody was ever asked. */
  @Test
  void aRequestThatWasSentWithoutAnyEmailIsAProblem() {
    moveTo("SENT");
    assertThat(problemsNow())
        .containsExactly("%s EMAIL_FAILED %s".formatted(request, clock.instant()));
    // The opened page says the same about it.
    assertThat(rows(opened(request), "emails", "email", "state", "madeAt"))
        .contains("REQUEST FAILED " + clock.instant());
    moveTo("OPENED");
    assertThat(opened(request).getList("emails.email")).doesNotContain("REQUEST");
    assertThat(problemsNow()).isEmpty();
    moveTo("SENT");
    addEmail("REQUEST", request, EmailState.NOT_SENT, clock.instant());
    assertThat(problemsNow()).isEmpty();
  }

  @Test
  void aCodeAndAFormToSignCountOnlyWhileSomebodyNeedsThem() {
    addEmail("FORM_TO_SIGN", one.signingPack(), EmailState.NO_MAILBOX, clock.instant());
    addEmail("UPLOAD_CODE", addCode(), EmailState.RETURNED, clock.instant());
    // It waits for its signature, so nobody has a link.
    assertThat(problemsNow()).hasSize(1);
    moveTo("RECEIVED");
    assertThat(problemsNow()).isEmpty();
    moveTo("OPENED");
    assertThat(problemsNow()).hasSize(1);
    // A new link came with a new email, so what came with the old one is over.
    clock.forward(Duration.ofSeconds(1));
    addEmail("REQUEST", request, EmailState.DELIVERED, clock.instant());
    assertThat(problemsNow()).isEmpty();
  }

  /** From every practice, one line for each kind, and the oldest first. */
  @Test
  void theOldestProblemOfAnyPracticeComesFirst() {
    var now = clock.instant();
    set(
        FILE
            + "state = 'SCANNING', finished_at = '"
            + now.minus(Duration.ofHours(2))
            + "'"
            + THE_FILE);
    set(
        FILE
            + "state = 'SCANNING', finished_at = '"
            + now.minus(Duration.ofHours(3))
            + "' WHERE id = '"
            + both.other().upload()
            + "'");
    moveTo("RECEIVED");
    addEmail("RECORD_ARRIVED", one.delivery(), EmailState.FAILED, now.minus(Duration.ofHours(4)));
    assertThat(problemsNow())
        .containsExactly(
            request + " EMAIL_FAILED " + now.minus(Duration.ofHours(4)),
            both.other().request() + " SCAN_LATE " + now.minus(Duration.ofHours(3)),
            request + " SCAN_LATE " + now.minus(Duration.ofHours(2)));
  }

  @Test
  void onlyTwoHundredProblemsAreListedAndThePageSaysSo() {
    set(
        """
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id, closed_reason, delete_at)
        SELECT gen_random_uuid(), r.pack_id, r.entry_id,
          '22' || substr('23456789CDFGHJKMNPQRTVWXY', 1 + n / 25, 1) || '-22'
            || substr('23456789CDFGHJKMNPQRTVWXY', 1 + n % 25, 1),
          'CLOSED', r.status_since, r.created_at, r.practice_id, 'EXPIRED',
          r.created_at - n * interval '10 days'
        FROM transfers.request r, generate_series(1, 201) n WHERE r.id = '{request}'\
        """);
    var found = getIn(token, PROBLEMS).jsonPath();
    assertThat(found.getList("problems")).hasSize(200);
    assertThat(found.getBoolean("more")).isTrue();
    assertThat(Instant.parse(found.getString("problems[0].since")))
        .isEqualTo(clock.instant().minus(Duration.ofDays(2010)));
  }

  /**
   * With some thousand Requests that wait for an answer, each with its emails. The limit is the one
   * that the product has for the whole question.
   */
  @Test
  void theListStaysFarBelowItsLimit() throws Exception {
    helper.makeTablesNew();
    twoPracticesAndTheSuperAdmin();
    var digit = "substr('23456789CDFGHJKMNPQRTVWXY', 1 + (n / %d) %% 25, 1)";
    set(
        """
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id, sent_to, sent_mark)
        SELECT gen_random_uuid(), r.pack_id, gen_random_uuid(),
          %s || %s || %s || '-' || '22' || %s, 'SENT', r.status_since, r.created_at, r.practice_id,
          'a@old.example', gen_random_uuid()
        FROM transfers.request r, generate_series(1, 6000) n WHERE r.id = '{request}';
        INSERT INTO core.email (id, practice_id, template, about_id, grant_id, state, report,
          message_id, valid_until, due_at)
        SELECT gen_random_uuid(), practice_id, t.name, id, CASE t.name WHEN 'REQUEST' THEN gen_random_uuid()
            END, 'SENT', CASE WHEN ascii(right(reference, 1)) %% 2 = 0 AND t.name <> 'REQUEST' THEN 'RETURNED'
            ELSE 'DELIVERED' END, gen_random_uuid(), '{now}', '{now}'
        FROM transfers.request, (VALUES ('REQUEST'), ('LINK_ENDS_SOON'), ('CHECK_DELAYED')) t (name)
        WHERE status = 'SENT' AND reference NOT LIKE '22%%'\
        """
            .formatted(
                digit.formatted(15625),
                digit.formatted(625),
                digit.formatted(25),
                digit.formatted(1)));
    helper.asAdministrator("ANALYZE");
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) > 5000 FROM transfers.request WHERE status = 'SENT'"))
        .containsExactly("t");
    var longest = LimitedTime.class.getDeclaredField("LONGEST");
    longest.setAccessible(true);
    var limit = Duration.ofMillis(Long.parseLong((String) longest.get(null)));
    var before = System.nanoTime();
    var found = problems.find();
    var took = Duration.ofNanos(System.nanoTime() - before);
    assertThat(found.stuck()).hasSize(200);
    assertThat(found.isMoreLeft()).isTrue();
    assertThat(found.stuck())
        .allSatisfy(one -> assertThat(one.problem()).isEqualTo(SupportProblem.EMAIL_FAILED));
    assertThat(took).isLessThan(limit.dividedBy(2));
  }

  // CHANGE

  /** Every method at every address. Only an opening writes, and only its one entry. */
  @Test
  void nothingCanBeChanged() {
    practices.addPaperForm(one);
    var before = everything();
    var addresses =
        List.of(SEARCH, PROBLEMS, LOG, pathOf(request), "/api/staff/support/requests/" + request);
    var works = 0;
    for (var address : addresses) {
      for (var method : List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")) {
        var answer =
            on(STAFF_HOST)
                .header("Origin", "http://" + STAFF_HOST)
                .header("Cookie", SignInHelper.COOKIE + "=" + token)
                .contentType("application/json")
                .body(address.equals(SEARCH) ? "{\"practice\": \"" + one.id() + "\"}" : "{}")
                .request(method, address);
        if (!method.equals("OPTIONS") && answer.statusCode() == 200) {
          works++;
        } else if (!method.equals("OPTIONS")) {
          assertThat(answer.statusCode()).as("%s %s", method, address).isIn(403, 404, 405);
        }
      }
    }
    assertThat(works).isEqualTo(4);
    assertThat(openings()).isEqualTo(1);
    helper.asAdministrator("DELETE FROM core.history WHERE type = 'SUPPORT_REQUEST_OPENED'");
    assertThat(everything()).isEqualTo(before);
  }

  /** One sum for each table. */
  private Map<String, String> everything() {
    var found = new TreeMap<String, String>();
    for (var table :
        helper.asAdministrator(
            """
            SELECT format('%I.%I', schemaname, tablename) FROM pg_tables
            WHERE schemaname IN ('core', 'transfers')\
            """)) {
      found.put(
          table,
          helper
              .asAdministrator(
                  "SELECT count(*) || ' ' || coalesce(md5(string_agg(t::text, '|' ORDER BY t::text)), '')"
                      + " FROM %s t".formatted(table))
              .getFirst());
    }
    assertThat(found).hasSizeGreaterThan(50);
    return found;
  }

  // SEARCHED

  /**
   * Q-57 with the answers of the server. SupportEntryTest does the same for each function, and with
   * every column. Here each column has a word of its own that takes one.
   */
  @Test
  void noWordThatSomebodyTypedIsInAnyAnswer() {
    practices.addReceipt(one);
    practices.addPaperForm(one);
    moveTo("SENT");
    addEmail("RECORD_ARRIVED", one.delivery(), EmailState.RETURNED, clock.instant());
    addEmail("FILES_DELETED_SOON", one.delivery(), EmailState.NOT_SENT, clock.instant());
    for (var event : RequestEvent.values()) {
      addEntry(event.name(), request, "{\"NAME\": \"qword0x\", \"REASON\": \"qword0x\"}");
    }
    var columns = new TreeMap<Integer, String>();
    for (var column :
        helper.asAdministrator(
            """
            SELECT format('%I.%I %I', nspname, relname, attname)
            FROM pg_attribute a JOIN pg_class c ON c.oid = attrelid
              JOIN pg_namespace n ON n.oid = relnamespace
            WHERE relkind IN ('r', 'p') AND attnum > 0 AND NOT attisdropped AND attgenerated = ''
              AND nspname IN ('core', 'transfers') AND atttypid = 'text'::regtype ORDER BY 1\
            """)) {
      var number = columns.size() + 1;
      var parts = column.split(" ");
      columns.put(number, parts[0] + "." + parts[1]);
      for (var shape :
          List.of(
              "'qword%dx ' || replace(ctid::text, ',', '-')",
              "'qword%dx' || translate(ctid::text, '(,)', '') || '@typed.example'",
              "'https://qword%dx.example/' || translate(ctid::text, '(,)', '')",
              "'qword%dx' || translate(ctid::text, '(,)', '')")) {
        try {
          set(
              "UPDATE %1$s SET %2$s = %3$s WHERE %2$s IS NOT NULL"
                  .formatted(parts[0], parts[1], shape.formatted(number)));
          break;
        } catch (IllegalStateException e) {
          // The database takes only its own values there, or another shape.
          helper.asAdministrator("SET session_replication_role = DEFAULT");
        }
      }
    }
    var taken =
        columns.entrySet().stream()
            .filter(one -> {
              var place = one.getValue().lastIndexOf('.');
              return helper
                  .asAdministrator(
                      "SELECT EXISTS (SELECT FROM %s WHERE %s LIKE '%%qword%dx%%')"
                          .formatted(
                              one.getValue().substring(0, place),
                              one.getValue().substring(place + 1),
                              one.getKey()))
                  .equals(List.of("t"));
            })
            .map(Map.Entry::getValue)
            .toList();
    assertThat(taken)
        .contains(
            "core.incoming_file.name",
            "core.refused_file.name",
            "core.person.email",
            "core.email.subject",
            "transfers.signer.name",
            "transfers.paper_form.signer_email",
            "transfers.request.sent_to",
            "transfers.request_note.text",
            "transfers.files_asked.message",
            "transfers.signing_pack.patient_name");

    var lists = List.of("core.practice.name", "transfers.directory_entry.name");
    for (var answer :
        Map.of(
                open(request),
                List.of(
                    "core.practice.name",
                    "transfers.directory_entry.name",
                    "transfers.signing_pack.patient_name"),
                postIn(token, SEARCH, Map.of("practice", one.id())),
                lists,
                postIn(token, SEARCH, Map.of("reference", referenceOf(request))),
                lists,
                getIn(token, PROBLEMS),
                lists,
                getIn(token, LOG),
                List.of("core.person.email", "core.practice.name"))
            .entrySet()) {
      answer.getKey().then().statusCode(200);
      assertThat(
              Pattern.compile("qword(\\d+)x")
                  .matcher(answer.getKey().asString())
                  .results()
                  .map(one -> columns.getOrDefault(Integer.valueOf(one.group(1)), "a detail"))
                  .distinct()
                  .sorted())
          .as(answer.getKey().asString())
          .containsExactlyElementsOf(answer.getValue());
    }
    assertOnlyIdsOfRequestsAndEntries(open(request));
  }

  /** An ID of a person, a file or a link would lead on to somebody. */
  private void assertOnlyIdsOfRequestsAndEntries(Response answer) {
    var ids =
        Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
            .matcher(answer.asString())
            .results()
            .map(one -> one.group())
            .distinct()
            .toList();
    assertThat(ids).contains(request.toString());
    for (var id : ids) {
      if (!id.equals(request.toString())) {
        assertThat(
                helper.asAdministrator(
                    "SELECT count(*) FROM core.history WHERE id = '%s'".formatted(id)))
            .as(id)
            .containsExactly("1");
      }
    }
  }

  // OTHERS

  /** AccessTest asks everybody, and here somebody in a practice with what really is there. */
  @Test
  void whoeverIsNotTheSuperAdminHearsThatThereIsNoSuchAddress() {
    var never = getIn(token, "/api/staff/never-there");
    practices.checkCompletely(one, "0255501199");
    var help = SignInHelper.startHelping(token, one.id());
    var sessions =
        List.of(
            practices.sessionOf(one, "PRACTICE_ADMIN", null),
            practices.sessionOf(one, "STAFF", null),
            "invented");
    var answers = new ArrayList<Response>();
    for (var session : sessions) {
      answers.add(postIn(session, pathOf(request), ""));
      answers.add(postIn(session, SEARCH, Map.of("practice", one.id())));
      answers.add(postIn(session, SEARCH, Map.of("reference", referenceOf(request))));
      answers.add(getIn(session, PROBLEMS));
      answers.add(getIn(session, LOG));
    }
    answers.add(SignInHelper.callHelping(token, help, "POST", pathOf(request), null));
    answers.add(SignInHelper.callHelping(token, help, "GET", PROBLEMS, null));
    answers.add(SignInHelper.callHelping(token, help, "GET", LOG, null));
    for (var answer : answers) {
      assertThat(answer.statusCode()).isEqualTo(404);
      assertThat(answer.asString()).isEqualTo(never.asString());
      assertThat(answer.contentType()).isEqualTo(never.contentType());
      assertThat(answer.headers().asList().stream().map(one -> one.getName()).toList())
          .containsExactlyInAnyOrderElementsOf(
              never.headers().asList().stream().map(one -> one.getName()).toList());
    }
    assertThat(openings()).isZero();
  }

  /** The Super Admin finds it on the address of the staff, and on no other one. */
  @Test
  void itIsOnlyOnTheAddressOfTheStaff() {
    for (var host : List.of(STAFF_HOST, VISITOR_HOST, "localhost", "elsewhere.example")) {
      var expected = host.equals(STAFF_HOST) ? 200 : 404;
      assertThat(
              List.of(
                  call(host, token, "POST", pathOf(request), "application/json", "*/*"),
                  call(host, token, "POST", SEARCH, "application/json", "*/*"),
                  call(host, token, "GET", PROBLEMS, null, "*/*"),
                  call(host, token, "GET", LOG, null, "*/*")))
          .as(host)
          .allSatisfy(answer -> assertThat(answer.statusCode()).isEqualTo(expected));
    }
  }

  private Response call(
      String host, String session, String method, String path, String type, String accept) {
    var question = on(host).header("Origin", "http://" + host).header("Accept", accept);
    if (session != null) {
      question.header("Cookie", SignInHelper.COOKIE + "=" + session);
    }
    if (type != null) {
      question
          .contentType(type)
          .body(path.equals(SEARCH) ? "{\"practice\": \"" + one.id() + "\"}" : "{}");
    }
    return question.request(method, path);
  }

  /** The framework answers these before anybody asks who it is: 405, 406 and 415. */
  @Test
  void aWrongCallSaysNeitherThatThereIsSomething() {
    practices.checkCompletely(one, "0255501199");
    var never = "/api/staff/never-there";
    for (var session :
        Arrays.asList(
            null,
            "invented",
            practices.sessionOf(one, "PRACTICE_ADMIN", null),
            practices.sessionOf(one, "STAFF", null))) {
      for (var wrong :
          List.of(
              List.of("PUT", PROBLEMS, "application/json", "*/*"),
              List.of("DELETE", LOG, "application/json", "*/*"),
              List.of("PATCH", SEARCH, "application/json", "*/*"),
              List.of("POST", PROBLEMS, "application/json", "*/*"),
              List.of("PUT", pathOf(request), "application/json", "*/*"),
              List.of("OPTIONS", PROBLEMS, "application/json", "*/*"),
              List.of("POST", SEARCH, "text/plain", "*/*"),
              List.of("POST", SEARCH, "application/xml", "*/*"),
              List.of("POST", SEARCH, "application/json", "text/plain"),
              List.of("POST", pathOf(request), "application/json", "image/png"),
              List.of("POST", pathOf(request), "application/json", "text/html"))) {
        var answer =
            call(STAFF_HOST, session, wrong.get(0), wrong.get(1), wrong.get(2), wrong.get(3));
        var expected = call(STAFF_HOST, session, wrong.get(0), never, wrong.get(2), wrong.get(3));
        assertThat(whole(answer)).as("%s with %s", wrong, session).isEqualTo(whole(expected));
        assertThat(answer.statusCode()).as("%s", wrong).isEqualTo(404);
      }
    }
    assertThat(openings()).isZero();
  }

  /** Status, body and every header but the time. */
  private static String whole(Response answer) {
    return answer.statusCode()
        + " "
        + answer.headers().asList().stream()
            .filter(one -> !one.getName().equalsIgnoreCase("date"))
            .map(one -> one.getName().toLowerCase(Locale.ROOT) + ": " + one.getValue())
            .sorted()
            .toList()
        + " "
        + answer.asString();
  }
}
