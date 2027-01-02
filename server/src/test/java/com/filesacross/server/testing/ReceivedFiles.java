package com.filesacross.server.testing;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.TestSender.send;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.files.Compared;
import com.filesacross.core.files.RemovalWork;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.server.testing.OpenedRequests.Asked;
import com.filesacross.server.testing.OpenedRequests.How;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.ReleaseWork;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

/**
 * Files that an Old Practice sent and that the practice received, all of it through the server, for
 * the tests of what ends them (Story 4.8). The Request is at Received.
 */
@ApplicationScoped
public class ReceivedFiles {

  public static final ZoneId SYDNEY = ZoneId.of("Australia/Sydney");

  public static final Asked CLINIC =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000fa"),
          "Middle Street Clinic",
          "Dubbo",
          "0255501010",
          "7KQ-4TX");

  private static final Asked SURGERY =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000fb"),
          "Zebra Surgery",
          "Lithgow",
          "0255505050",
          "GGG-GGH");

  public static final String NAME = remember("Zoë invented ending.pdf");

  /** The one that {@link OpenedRequests} gives the practice, with all checks. */
  public static final String INBOX = "checked@clinic.example";

  private final SignInHelper helper;
  private final TestClock clock;
  private final TestUploads store;
  private final TestRecords records;
  private final TestSender sender;
  private final TwoPractices practices;
  private final OpenedRequests requests;
  private final ReleaseWork releases;
  private final RemovalWork removals;
  private final EmailWorker emails;
  private final PersonEmails people;
  private final CleanUp cleanUp;

  private Practice practice;
  private Practice stranger;
  private Opened opened;
  private Opened other;
  private Person admin;
  private String session;
  private String address;

  ReceivedFiles(
      SignInHelper helper,
      TestClock clock,
      TestUploads store,
      TestRecords records,
      TestSender sender,
      TwoPractices practices,
      OpenedRequests requests,
      ReleaseWork releases,
      RemovalWork removals,
      EmailWorker emails,
      PersonEmails people,
      CleanUp cleanUp) {
    this.helper = helper;
    this.clock = clock;
    this.store = store;
    this.records = records;
    this.sender = sender;
    this.practices = practices;
    this.requests = requests;
    this.releases = releases;
    this.removals = removals;
    this.emails = emails;
    this.people = people;
    this.cleanUp = cleanUp;
  }

  /** Two opened Requests of one practice, and another practice. */
  public void begin() {
    helper.startEmpty();
    var both = practices.add();
    practice = both.one();
    stranger = both.other();
    practices.nothingIsSigned();
    var all = requests.open(practice, How.DRAWN, List.of(CLINIC, SURGERY));
    opened = all.get(0);
    other = all.get(1);
    admin = practices.person(practice, "PRACTICE_ADMIN");
    session = practices.sessionOf(admin);
    address =
        one(
            "SELECT address FROM transfers.directory_address WHERE entry_id = '%s'"
                .formatted(CLINIC.entry()));
    helper.asAdministrator("TRUNCATE core.history, core.email, core.outside_entry");
    SentEmails.clear();
    sender.clear();
    records.clear();
  }

  /**
   * After each test. Nobody and no file may be named in what stays or leaves. Only an email to the
   * Patient has an address of the Patient, to which it goes.
   */
  public void end() {
    helper.asAdministrator("DROP FUNCTION IF EXISTS transfers.invented_failure CASCADE");
    clock.runNormally();
    Sites.on(Sites.VISITOR_HOST).get("/api/visitor/nothing");
    sender.clear();
    records.clear();
    var left = new ArrayList<>(helper.asAdministrator("SELECT h::text FROM core.history h"));
    left.addAll(
        helper.asAdministrator(
            """
            SELECT CASE WHEN template LIKE 'PERSON\\_%%' AND recipient = '%s'
              THEN (to_jsonb(e) - 'recipient')::text ELSE e::text END FROM core.email e\
            """
                .formatted(OpenedRequests.EMAIL)));
    left.addAll(helper.asAdministrator("SELECT o::text FROM core.outside_entry o"));
    people.others().forEach(email -> left.add(email.toString() + email.text()));
    for (var email : people.left()) {
      assertThat(email.to()).isEqualTo(OpenedRequests.EMAIL);
      left.add(email.subject() + email.text() + email.sender());
    }
    assertThat(String.join("\n", left))
        .doesNotContain(
            "invented ending",
            OpenedRequests.PATIENT,
            OpenedRequests.PREVIOUS_NAME,
            OpenedRequests.EMAIL,
            OpenedRequests.SIGNER,
            TestSender.NAME,
            "store.example",
            // An ID can hold the year alone.
            "1961-04-23",
            "23 April 1961");
  }

  public Practice practice() {
    return practice;
  }

  public Practice stranger() {
    return stranger;
  }

  public Opened opened() {
    return opened;
  }

  public Opened other() {
    return other;
  }

  public Person admin() {
    return admin;
  }

  public String session() {
    return session;
  }

  /** Of the Old Practice. */
  public String address() {
    return address;
  }

  public String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  public String count(String table) {
    return one("SELECT count(*) FROM " + table);
  }

  // What came

  /** In this order, and nobody has downloaded one yet. */
  public List<String> receive(int count) {
    return receive(opened, count);
  }

  public List<String> receive(Opened by, int count) {
    var files =
        IntStream.range(0, count).mapToObj(at -> sender.upload(by, at + " " + NAME)).toList();
    send(by, files.toArray(String[]::new)).then().statusCode(200);
    files.forEach(file -> sender.check(file, Compared.MATCHED));
    releases.runDue();
    assertThat(status(by)).isEqualTo("RECEIVED");
    return files;
  }

  /** The same, and each was downloaded once. */
  public List<String> downloaded(int count) {
    var files = receive(count);
    files.forEach(file -> download(file).then().statusCode(200));
    return files;
  }

  /**
   * One file more, as the practice gets it after somebody asked for more files, without the way to
   * it. MoreFilesTest goes that way.
   *
   * @param file whose copy it is
   */
  public String laterRound(String file, int round, boolean isDownloaded) {
    return laterRound(file, round, isDownloaded, 30);
  }

  /**
   * @param days after which its time is over
   */
  public String laterRound(String file, int round, boolean isDownloaded, int days) {
    var id = UUID.randomUUID().toString();
    var now = clock.instant();
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        INSERT INTO transfers.delivery SELECT (jsonb_populate_record(d, jsonb_build_object(
            'id', '%2$s', 'press', '%2$s', 'round', %3$d, 'sent_at', '%5$s', 'released_at', '%5$s',
            'first_warned_for', NULL, 'last_warned_for', NULL, 'last_warned_at', NULL))).*
          FROM transfers.delivery d
          WHERE id = (SELECT subject_id FROM core.incoming_file WHERE id = '%1$s');
        INSERT INTO core.incoming_file SELECT (jsonb_populate_record(f, jsonb_build_object(
            'id', '%4$s', 'subject_id', '%2$s', 'stored_name', '%4$s', 'number', 1,
            'state', 'PASSED', 'name', '%8$s', 'removing_since', NULL,
            'passed_at', '%5$s', 'delete_at', '%6$s', 'first_downloaded_at', %7$s))).*
          FROM core.incoming_file f WHERE id = '%1$s'\
        """
            .formatted(
                file,
                UUID.randomUUID(),
                round,
                id,
                now,
                now.atZone(SYDNEY).plusDays(days).toInstant(),
                isDownloaded ? "'" + now + "'" : "NULL",
                NAME));
    records.lay(UUID.fromString(id), Long.parseLong(of(file, "size")));
    return id;
  }

  public void findVirus(String file) {
    helper.asAdministrator(
        "UPDATE core.incoming_file SET virus_found_at = '%s' WHERE id = '%s'"
            .formatted(clock.instant(), file));
  }

  /** Behind the back of the rules, for what no program does yet. */
  public void setStatus(String status) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET status = '%s', closed_reason = %s WHERE id = '%s'\
        """
            .formatted(
                status, status.equals("CLOSED") ? "'CLOSED_BY_STAFF'" : "NULL", opened.request()));
  }

  public String of(String file, String columns) {
    return String.join(
        "",
        helper.asAdministrator(
            "SELECT concat_ws(' ', %s) FROM core.incoming_file WHERE id = '%s'"
                .formatted(columns, file)));
  }

  /** Empty once the row is gone. */
  public String stateOf(String file) {
    return of(file, "state");
  }

  public String deliveryOf(String file) {
    return of(file, "subject_id");
  }

  public Instant endOf(String file) {
    return Instant.parse(
        of(file, "to_char(delete_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US\"Z\"')"));
  }

  public String status() {
    return status(opened);
  }

  public String status(Opened of) {
    return one("SELECT status FROM transfers.request WHERE id = '%s'".formatted(of.request()));
  }

  /** The oldest first. */
  public List<String> history(String... types) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE subject_id = '%s' AND type IN ('%s') ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(opened.request(), String.join("', '", types)));
  }

  /**
   * What goes to the log outside the database, the kinds with their subjects. Not that the other
   * Request ran out meanwhile, which nobody answers in these tests.
   */
  public List<String> outside() {
    return helper.asAdministrator(
        "SELECT concat_ws(' ', kind, subject_id, mark) FROM core.outside_entry WHERE subject_id <> '%s' ORDER BY kind, subject_id"
            .formatted(other.request()));
  }

  public List<String> waiting(String template) {
    return helper.asAdministrator(
        "SELECT concat_ws(' ', recipient, subject) FROM core.email WHERE template = '%s' AND state = 'WAITING'"
            .formatted(template));
  }

  // Who does something

  /** After the time of the last one is over. */
  public void signInAgain() {
    session = practices.sessionOf(admin);
  }

  public String path(Practice of, String request, String what) {
    return "/api/staff/practices/%s/requests/%s/%s".formatted(of.id(), request, what);
  }

  public Response download(String file) {
    return postIn(
        session,
        path(practice, opened.request(), "files/" + file + "/download"),
        Map.of("openedBy", admin.email()));
  }

  public JsonPath page() {
    var answer =
        postIn(
            session,
            path(practice, opened.request(), "open"),
            Map.of("page", UUID.randomUUID(), "openedBy", admin.email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  /** The open Requests as the Map gets them, this one first. */
  public JsonPath onMap() {
    var answer =
        SignInHelper.getIn(
            session, "/api/staff/practices/%s/requests/open".formatted(practice.id()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  /** What a page sends that was loaded just now. The first one is of the newest time. */
  public Map<String, Object> press(Person by, List<String> files) {
    var body = new HashMap<String, Object>();
    body.put("pressedBy", by.email());
    body.put("newest", deliveryOf(files.getFirst()));
    body.put("files", files);
    body.put(
        "blocked",
        helper.asAdministrator(
            "SELECT id FROM core.incoming_file WHERE virus_found_at IS NOT NULL AND id::text = ANY ('{%s}')"
                .formatted(String.join(",", files))));
    body.put("confirmed", true);
    return body;
  }

  public Response confirm(List<String> files) {
    return confirm(press(admin, files));
  }

  public Response confirm(Map<String, Object> body) {
    return postIn(session, path(practice, opened.request(), "right-patient"), body);
  }

  // What the server does by itself

  /** The hourly job alone. */
  public void work() {
    helper.asAdministrator("UPDATE core.job SET due_at = '-infinity' WHERE type = 'CLEAN_UP'");
    cleanUp.runDue();
  }

  /** The hourly job, and then the emails. Gives those that left. */
  public List<Email> workAt(Instant moment) {
    clock.stopAt(moment);
    SentEmails.clear();
    work();
    emails.sendDue();
    return sent();
  }

  /** About this Request. The other one has its own times. */
  public static List<Email> sent() {
    return SentEmails.all().stream()
        .filter(email -> email.subject().contains(CLINIC.reference()))
        .toList();
  }

  public static Instant moment(String local) {
    return LocalDateTime.parse(local).atZone(SYDNEY).toInstant();
  }

  /** Until nothing can be left: each store is asked twice, an hour apart. */
  public void remove() {
    for (var time = 0; time < 3; time++) {
      removals.runDue();
      clock.forward(Duration.ofHours(1));
    }
    removals.runDue();
  }

  public void assertNoCopyIsLeft() {
    assertThat(records.names()).isEmpty();
    assertThat(store.countFiles()).isZero();
    assertThat(count("core.incoming_file")).isEqualTo("0");
  }

  public void suspend() {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '%1$s';
        INSERT INTO core.practice_stop (id, practice_id, kind, reason, started_at, started_by)
        VALUES (gen_random_uuid(), '%1$s', 'SUSPENDED', 'An invented reason', '%2$s',
          gen_random_uuid())\
        """
            .formatted(practice.id(), clock.instant()));
  }

  public void endSuspension() {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE core.practice SET status = 'ACTIVE' WHERE id = '%1$s';
        UPDATE core.practice_stop SET ended_at = '%2$s', ended_by = gen_random_uuid()
        WHERE practice_id = '%1$s' AND ended_at IS NULL\
        """
            .formatted(practice.id(), clock.instant()));
  }

  public void withoutInbox() {
    helper.asAdministrator(
        "SET LOCAL session_replication_role = replica; DELETE FROM core.practice_check WHERE practice_id = '%s'"
            .formatted(practice.id()));
  }

  /** Each change like this fails from now on. */
  public void fail(String table, String change, String when) {
    helper.asAdministrator(
        """
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          AS $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER invented_failure BEFORE %s ON %s
          FOR EACH ROW WHEN (%s) EXECUTE FUNCTION transfers.invented_failure()\
        """
            .formatted(change, table, when));
  }

  /** Each time that a receipt is begun, between the two questions. */
  public void whileTheReceiptIsWritten(String sql) {
    helper.asAdministrator(
        """
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          SECURITY DEFINER SET session_replication_role = replica
          AS $$ BEGIN %s; RETURN NEW; END $$;
        CREATE TRIGGER invented_failure AFTER INSERT ON core.stored_file
          FOR EACH ROW WHEN (NEW.purpose = 'RECEIPT') EXECUTE FUNCTION transfers.invented_failure()\
        """
            .formatted(sql));
  }

  /**
   * Each confirmation waits in its last transaction while {@link #END_OF_ALL} is held. It has given
   * up the files by then, and holds everything that it needs.
   */
  public void stopAtTheEnd() {
    helper.asAdministrator(
        """
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          AS $$ BEGIN PERFORM pg_advisory_xact_lock(48); RETURN NEW; END $$;
        CREATE TRIGGER invented_failure BEFORE UPDATE ON transfers.request
          FOR EACH ROW WHEN (NEW.status = 'COMPLETE') EXECUTE FUNCTION transfers.invented_failure()\
        """);
  }

  public static final String END_OF_ALL = "SELECT pg_advisory_xact_lock(48)";

  public void failNoMore() {
    helper.asAdministrator("DROP FUNCTION IF EXISTS transfers.invented_failure CASCADE");
  }
}
