package com.filesacross.server.testing;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * A form for two Old Practices that Staff can email, and what whoever gets the email does with it.
 * One test of the practice and one of the visitor begin with it.
 */
@ApplicationScoped
public class EmailedForm {

  public static final String NAME = remember("Zoë Invented-Athome");
  public static final String BORN = "23 April 1961";
  public static final String RIGHT = "23/4/1961";
  public static final String WRONG = "24/4/1961";
  public static final String PATIENT_EMAIL = remember("zoe.athome@patient.example");
  public static final String PATIENT_PHONE = remember("0491570156");
  public static final String SIGNER = remember("signer.athome@patient.example");
  public static final String PRACTICE_PHONE = remember("0255501199");

  /** While another transaction holds it, every change of the practice waits. */
  public static final String PRACTICE_LOCK =
      "SELECT 1 FROM core.practice WHERE abn = '%s' FOR UPDATE".formatted(TwoPractices.ABN);

  private static final List<List<Integer>> LINE = List.of(List.of(100, 200, 400, 100, 700, 300));

  private final SignInHelper helper;
  private final TestClock clock;
  private final TwoPractices practices;
  private final EmailWorker emails;

  /** In so many days. */
  private static final int APPOINTMENT = 40;

  private Both both;
  private Person staff;
  private String session;
  private String pack;

  /** The Request to the second Old Practice. */
  private String second;

  EmailedForm(SignInHelper helper, TestClock clock, TwoPractices practices, EmailWorker emails) {
    this.helper = helper;
    this.clock = clock;
    this.practices = practices;
    this.emails = emails;
  }

  /** Nobody has signed it, no code was shown, and its Requests close after 14 days. */
  public void prepare() {
    helper.startEmpty();
    addForm();
  }

  /** The same at a time when the real buttons of a suspension work. */
  public void prepareLater() {
    helper.startEmptyLater();
    addForm();
  }

  private void addForm() {
    both = practices.add();
    practices.nothingIsSigned();
    practices.check(both.one(), PRACTICE_PHONE);
    staff = practices.person(both.one(), "STAFF");
    pack = both.one().signingPack().toString();
    second =
        one(
            """
            INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
              created_at, practice_id)
            SELECT gen_random_uuid(), pack_id, '%s', 'QQQ-QQQ', status, status_since, created_at,
              practice_id FROM transfers.request WHERE id = '%s' RETURNING id\
            """
                .formatted(both.other().directoryEntry(), both.one().request()));
    helper.asAdministrator(
        """
        UPDATE transfers.signing_pack SET patient_name = '%s', previous_name = NULL,
          date_of_birth = '1961-04-23', patient_email = '%s', patient_phone = '%s',
          appointment_date = '%s' WHERE id = '%s'\
        """
            .formatted(NAME, PATIENT_EMAIL, PATIENT_PHONE, day(APPOINTMENT), pack));
    helper.asAdministrator(
        """
        UPDATE transfers.request SET status_since = '%1$s', sign_by = '%1$s'::timestamptz
          + interval '14 days' WHERE pack_id = '%2$s'\
        """
            .formatted(clock.instant(), pack));
    helper.asAdministrator("DELETE FROM core.access_grant");
    helper.asAdministrator("DELETE FROM core.email");
    helper.asAdministrator("TRUNCATE core.history");
    signInAgain();
  }

  public Both both() {
    return both;
  }

  public Person staff() {
    return staff;
  }

  public String session() {
    return session;
  }

  public String pack() {
    return pack;
  }

  public List<String> requests() {
    return List.of(both.one().request().toString(), second);
  }

  /** A session doesn't last for days. */
  public void signInAgain() {
    session = practices.sessionOf(staff);
  }

  public String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  // What Staff do.

  public String staffPath(String what) {
    return "/api/staff/practices/%s/signing-packs/%s%s".formatted(both.one().id(), pack, what);
  }

  public Response send(String address, Object seen) {
    var body = new HashMap<String, Object>();
    body.put("typedBy", staff.email());
    body.put("address", address);
    if (seen != null) {
      body.put("seen", seen);
    }
    return postIn(session, staffPath("/form/email"), body);
  }

  /** As the page does it, which knows the last one. */
  public Response send(String address) {
    return send(address, progress().getString("emailed.form"));
  }

  public JsonPath progress() {
    var answer = getIn(session, staffPath("/form"));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  public String state() {
    return progress().getString("emailed.state");
  }

  /** What Staff see of the Patient, which is recorded. */
  public JsonPath openRequest() {
    var answer =
        postIn(
            session,
            "/api/staff/practices/%s/requests/%s/open"
                .formatted(both.one().id(), requests().getFirst()),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  /** Emails with a form that haven't left. */
  public String waiting() {
    return one(
        "SELECT count(*) FROM core.email WHERE state = 'WAITING' AND template = 'FORM_TO_SIGN'");
  }

  /** The email that left just now. */
  public Email leaves() {
    SentEmails.clear();
    emails.sendDue();
    var sent = SentEmails.all();
    assertThat(sent).hasSize(1);
    return sent.getFirst();
  }

  /** The token of a new link, from its email. */
  public String link() {
    send(SIGNER).then().statusCode(204);
    return SentEmails.tokenIn(leaves());
  }

  /** The token of a code for the tablet or the phone. */
  public String code(String device) {
    var answer =
        postIn(
            session, staffPath("/form/code"), Map.of("typedBy", staff.email(), "device", device));
    answer.then().statusCode(200);
    var address = answer.jsonPath().getString("address");
    return remember(address.substring(address.indexOf('=') + 1));
  }

  private LocalDate day(int days) {
    return LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).plusDays(days);
  }

  /** In so many days, as somebody types it. */
  public String appointment(int days) {
    return DateTimeFormatter.ofPattern("d/M/yyyy", Locale.ROOT).format(day(days));
  }

  public Response change(String field, Object value) {
    return change(
        field, value, List.of(both.one().directoryEntry(), both.other().directoryEntry()));
  }

  public Response change(String field, Object value, List<UUID> oldPractices) {
    var details = new HashMap<String, Object>();
    details.put("name", NAME);
    details.put("dateOfBirth", RIGHT);
    details.put("email", PATIENT_EMAIL);
    details.put("phone", PATIENT_PHONE);
    details.put("someoneElseSigns", false);
    details.put("appointment", appointment(APPOINTMENT));
    if (field != null) {
      details.put(field, value);
    }
    return postIn(
        session,
        staffPath(""),
        Map.of(
            "typedBy",
            staff.email(),
            "version",
            Integer.valueOf(
                one("SELECT version FROM transfers.signing_pack WHERE id = '%s'".formatted(pack))),
            "page",
            UUID.randomUUID(),
            "details",
            details,
            "oldPractices",
            oldPractices,
            "shown",
            List.of()));
  }

  /** As if the Super Admin couldn't accept the second Old Practice. Otherwise it waits first. */
  public void rejectEntry() {
    setRejected(true);
  }

  /** As if that had been a mistake. */
  public void acceptEntry() {
    setRejected(false);
  }

  private void setRejected(boolean isRejected) {
    helper.asAdministrator(
        "SET session_replication_role = replica; UPDATE transfers.directory_entry"
            + " SET needs_approval = %1$s, is_rejected = %1$s WHERE id = '%2$s'"
                .formatted(isRejected, both.other().directoryEntry())
            + "; SET session_replication_role = DEFAULT");
  }

  public String untilSeenBySomebodyNew() {
    signInAgain();
    return progress().getString("emailed.until");
  }

  /** It was suspended for so long, and that is over now. Nothing else of a suspension happens. */
  public void wasSuspendedFor(Duration time) {
    var from = Timestamp.from(clock.instant());
    clock.forward(time);
    helper.changeOne(
        """
        INSERT INTO core.practice_stop (id, kind, reason, started_at, started_by, ended_at, ended_by,
          practice_id)
        VALUES (?, 'SUSPENDED', 'An invented reason', ?, ?, ?, ?, ?)\
        """,
        UUID.randomUUID(),
        from,
        UUID.randomUUID(),
        Timestamp.from(clock.instant()),
        UUID.randomUUID(),
        both.one().id());
    signInAgain();
  }

  // What whoever signs does.

  public static Response visit(String visitor, String path, Object body) {
    var request = Sites.on(VISITOR_HOST).header("Origin", VISITOR_ORIGIN);
    if (visitor != null) {
      request.header("Cookie", SignInHelper.VISITOR + "=" + visitor);
    }
    if (body != null) {
      request.contentType("application/json").body(body);
    }
    return request.post("/api/visitor/forms/" + path);
  }

  public static Response give(String visitor, String token, String typed) {
    return visit(visitor, "from-email", Map.of("token", token, "dateOfBirth", typed));
  }

  /**
   * A form that is open in a browser.
   *
   * @param cookie of that browser
   */
  public record Open(String cookie, String form, Response answer) {

    public static Open in(Response answer) {
      answer.then().statusCode(200);
      return new Open(
          remember(answer.getCookie(SignInHelper.VISITOR)),
          answer.jsonPath().getString("form"),
          answer);
    }

    public Response look() {
      return Sites.on(VISITOR_HOST)
          .header("Cookie", SignInHelper.VISITOR + "=" + cookie)
          .get("/api/visitor/forms/" + form);
    }

    public Response call(String what, Object body) {
      return visit(cookie, form + "/" + what, body);
    }

    /** As the page does it, with the words that it shows now. */
    public Response sign() {
      return call("sign", drawn());
    }

    public Map<String, Object> drawn() {
      var answer = look();
      answer.then().statusCode(200);
      return drawn(answer.jsonPath().getString("says.fingerprint"));
    }

    public static Map<String, Object> drawn(String fingerprint) {
      return new HashMap<>(
          Map.of(
              "fingerprint", fingerprint, "confirmed", true, "method", "DRAWN", "strokes", LINE));
    }
  }

  /** The right date, in a browser that has nothing open. */
  public Open open(String token) {
    return Open.in(give(null, token, RIGHT));
  }

  /** A code on a screen, in a browser that has nothing open. */
  public Open openCode(String code) {
    var opened = Open.in(visit(null, "open", Map.of("code", code)));
    opened.call("date-of-birth", Map.of("dateOfBirth", RIGHT)).then().statusCode(200);
    return opened;
  }

  /** Each grant for signing: its purpose, wrong tries and end. */
  public List<String> grants() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', purpose, tries, confirmed_at IS NOT NULL, end_reason)
        FROM core.access_grant WHERE purpose <> 'UPLOAD' ORDER BY made_at, id\
        """);
  }

  public String sessions() {
    return one("SELECT count(*) FROM core.visitor_session");
  }
}
