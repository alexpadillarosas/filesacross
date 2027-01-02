package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailRefusedException;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.SendingAddress;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.settings.Setting;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Asked;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.PersonEmails;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.ReminderEmails;
import com.filesacross.transfers.requests.ReminderPlans;
import com.filesacross.transfers.requests.Reminders;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Sendings;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * An Old Practice that doesn't answer is reminded (Story 5.1, FR-10). Everything is sent on
 * Thursday 24 December 2026, so without anything else the first reminder is due on Tuesday 29
 * December. By 11 am every mailbox has had its minute, which most of these use.
 */
@ServerTest
class RemindersTest {

  private static final ZoneId SYDNEY = ZoneId.of("Australia/Sydney");
  private static final String DUE = "2026-12-29T11:00";
  private static final String PATIENT = "Zebediah Quillfeather";
  private static final String MAILBOX = "desk@middle.example";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject Reminders reminders;
  @Inject ReminderPlans plans;
  @Inject ReminderEmails reminderEmails;
  @Inject EmailWorker emails;
  @Inject PersonEmails people;
  @Inject Sendings sendings;
  @Inject Outbox outbox;
  @Inject EmailSender recording;
  @Inject SendingAddress from;
  @Inject UploadLinks links;
  @Inject @Any Instance<ModuleEmails> modules;
  @Inject Gate gate;

  /** One Request that an Old Practice has. */
  private record Sent(Practice practice, UUID entry, String request, String address, Opened link) {}

  private final List<EmailReports.Report> reports = new ArrayList<>();
  private Practice one;
  private Practice two;
  private int number;
  private final List<String> logged = new ArrayList<>();
  private final Handler listener =
      new Handler() {
        @Override
        public void publish(LogRecord line) {
          synchronized (logged) {
            logged.add(new SimpleFormatter().formatMessage(line) + " " + line.getMessage());
          }
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
      };

  @BeforeEach
  void twoPracticesWithSignedForms() {
    helper.startEmpty();
    var both = practices.add();
    one = both.one();
    two = both.other();
    practices.nothingIsSigned();
    helper.asAdministrator("DELETE FROM transfers.address_change");
    helper.asAdministrator("DELETE FROM transfers.directory_call WHERE state = 'WAITING'");
    helper.asAdministrator("TRUNCATE transfers.past_hold");
    for (var practice : List.of(one, two)) {
      practices.checkCompletely(practice, "0255501199");
    }
    helper.asAdministrator(
        """
        UPDATE transfers.signing_pack SET patient_name = '%s', patient_email = 'zeb.q@patient.example',
          patient_phone = '0455509876'\
        """
            .formatted(remember(PATIENT)));
    helper.asAdministrator("DELETE FROM core.email");
    helper.asAdministrator("TRUNCATE core.history");
    number = 0;
    reports.clear();
    logged.clear();
    Logger.getLogger("").addHandler(listener);
  }

  @AfterEach
  void asBefore() {
    Logger.getLogger("").removeHandler(listener);
    failNoMore();
    clock.runNormally();
  }

  /** What was said in the log with these words. */
  private List<String> said(String words) {
    synchronized (logged) {
      return logged.stream().filter(line -> line.contains(words)).toList();
    }
  }

  private String ask(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  private String count(String rows) {
    return ask("SELECT count(*) FROM " + rows);
  }

  // What is there

  private UUID entry(String state) {
    var id = UUID.randomUUID();
    number++;
    helper.asAdministrator(
        """
        INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing, needs_approval)
        VALUES ('%s', 'Middle Clinic %s', 'Dubbo', '%s', '02555%05d', 'https://listing.example/%s', false)\
        """
            .formatted(id, number, state, 20_000 + number, id));
    return id;
  }

  private Sent send(Practice practice, UUID entry, boolean isUrgent) {
    number++;
    var digits = Integer.toString(512 + number, 8) + "00";
    var reference = new StringBuilder();
    digits.chars().map(digit -> digit + 2).forEach(digit -> reference.append((char) digit));
    reference.append("22").setLength(6);
    reference.insert(3, '-');
    var request =
        ask(
            """
            INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
              created_at, practice_id)
            SELECT gen_random_uuid(), pack_id, '%s', '%s', 'WAITING_FOR_SIGNATURE', status_since,
              created_at, practice_id FROM transfers.request WHERE id = '%s' RETURNING id\
            """
                .formatted(entry, reference, practice.request()));
    move(practice, request, Status.READY_TO_SEND, null);
    var address = addressOf(entry);
    press(practice, request, "send", address, isUrgent);
    return new Sent(
        practice, entry, request, address, opened(request, reference.toString(), entry));
  }

  private String addressOf(UUID entry) {
    return ask(
        "SELECT address FROM transfers.directory_address WHERE entry_id = '%s'".formatted(entry));
  }

  private void press(
      Practice practice, String request, String what, String address, boolean isUrgent) {
    pressOnly(practice, request, what, address, isUrgent);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
  }

  /** Somebody can still undo it. */
  private void pressOnly(
      Practice practice, String request, String what, String address, boolean isUrgent) {
    var staff = practices.person(practice, "STAFF");
    postIn(
            practices.sessionOf(staff),
            path(practice, request, what),
            Map.of(
                "pressedBy",
                staff.email(),
                "address",
                address,
                "urgent",
                isUrgent,
                "version",
                versionOf(request)))
        .then()
        .statusCode(204);
  }

  private int versionOf(String request) {
    return Integer.parseInt(
        ask("SELECT sending_version FROM transfers.request WHERE id = '%s'".formatted(request)));
  }

  private static String path(Practice practice, String request, String what) {
    return "/api/staff/practices/%s/requests/%s/%s".formatted(practice.id(), request, what);
  }

  /** The first email leaves, and a browser knows its link. It isn't open yet. */
  private Opened opened(String request, String reference, UUID entry) {
    SentEmails.clear();
    people.sendOthers();
    var token = remember(SentEmails.tokenIn(SentEmails.all().getFirst()));
    var link =
        ask(
            """
            SELECT id FROM core.access_grant
            WHERE purpose = 'UPLOAD' AND subject_id = '%s' AND ended_at IS NULL\
            """
                .formatted(request));
    return new Opened(
        new Asked(entry, "Middle Clinic", "Dubbo", "0255501010", reference),
        request,
        token,
        link,
        new LinkedHashMap<>());
  }

  /** The usual one: at an Old Practice in New South Wales, from the first practice. */
  private Sent sent() {
    return sent("NSW");
  }

  private Sent sent(String state) {
    var entry = entry(state);
    practices.confirmAddress(one, entry, MAILBOX);
    return send(one, entry, false);
  }

  private void move(Practice practice, String request, Status to, ClosedReason why) {
    transactions.run(
        PracticeScope.of(practice.id()),
        connection -> {
          lifecycle.change(connection, Actor.VISITOR, UUID.fromString(request), to, why);
          return null;
        });
  }

  private void move(Sent which, Status to) {
    move(which.practice(), which.request(), to, null);
  }

  private void set(Setting setting, int value) {
    var isOfPractice = setting.changedBy() == Setting.ChangedBy.PRACTICE_ADMIN;
    helper.asAdministrator(
        isOfPractice
            ? """
            INSERT INTO core.practice_setting (practice_id, key, value) VALUES ('%s', '%s', %s)
            ON CONFLICT (practice_id, key) DO UPDATE SET value = excluded.value\
            """
                .formatted(one.id(), setting.key(), value)
            : """
            INSERT INTO core.setting VALUES ('%s', %s)
            ON CONFLICT (key) DO UPDATE SET value = excluded.value\
            """
                .formatted(setting.key(), value));
  }

  /** One that is over, or that goes on without an end. */
  private void suspended(Instant began, Instant ended) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        INSERT INTO core.practice_stop (id, practice_id, kind, reason, started_at, started_by,
          ended_at, ended_by)
        VALUES (gen_random_uuid(), '%1$s', 'SUSPENDED', 'Invented', '%2$s', gen_random_uuid(), %3$s,
          %4$s)\
        """
            .formatted(
                one.id(),
                began,
                ended == null ? "NULL" : "'" + ended + "'",
                ended == null ? "NULL" : "gen_random_uuid()"));
    if (ended == null) {
      practices.suspend(one);
    }
  }

  private void held(UUID entry, String began, String ended) {
    at(began);
    practices.proposeAddress(two, entry, remember("other@middle.example"));
    at(ended);
    practices.takeBackAddress(entry);
  }

  // What happens

  /** By the clock in Sydney. */
  private static Instant moment(String local) {
    return LocalDateTime.parse(local).atZone(SYDNEY).toInstant();
  }

  private void at(String local) {
    clock.stopAt(moment(local));
  }

  /** The job, and then the emails. Gives the reminders that left. */
  private List<Email> remindedAt(String local) {
    at(local);
    SentEmails.clear();
    reminders.runDue();
    emails.sendDue();
    return left();
  }

  private static List<Email> left() {
    return SentEmails.all().stream()
        .filter(email -> email.subject().contains("Reminder: "))
        .toList();
  }

  private String made(Sent which) {
    return count("transfers.request_reminder WHERE request_id = '%s'".formatted(which.request()));
  }

  private String counted(Sent which) {
    return count(
        "transfers.request_reminder WHERE request_id = '%s' AND never_left_at IS NULL"
            .formatted(which.request()));
  }

  private List<String> historyOf(Sent which) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE subject_id = '%s' AND (type LIKE 'REMINDER%%' OR type = 'ANSWER_TIME_OVER')
        ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(which.request()));
  }

  private static final String MADE = "REMINDER_MADE JOB {\"NUMBER\": %s}";
  private static final String NEVER_LEFT = "REMINDER_NEVER_LEFT JOB {\"NUMBER\": 1}";
  private static final String UNCLEAR = "REMINDER_UNCLEAR JOB {\"NUMBER\": 1}";
  private static final String TIME_OVER = "ANSWER_TIME_OVER JOB {}";
  private static final String RAN_OUT = "REMINDERS_RAN_OUT JOB {}";

  private JsonPath page(Sent which) {
    var staff = practices.person(which.practice(), "STAFF");
    var answer =
        postIn(
            practices.sessionOf(staff),
            path(which.practice(), which.request(), "open"),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  /** How many were sent of how many, the day of the next one, and why there is none. */
  private String shown(Sent which) {
    var page = page(which);
    return Stream.of("sent", "most", "nextOn", "why")
        .map(name -> page.getString("sent.reminders." + name))
        .map(value -> value == null ? "-" : value)
        .reduce((before, next) -> before + " " + next)
        .orElseThrow();
  }

  private EmailWorker worker(EmailSender sender) {
    var given =
        new EmailReports() {
          @Override
          public List<Report> next() {
            return List.copyOf(reports);
          }

          @Override
          public void remove(Report report) {
            reports.remove(report);
          }
        };
    return new EmailWorker(transactions, outbox, sender, given, from, links, modules, gate, clock);
  }

  private String messageOf(String template) {
    return ask(
        "SELECT message_id FROM core.email WHERE template = '%s' AND message_id IS NOT NULL"
            .formatted(template));
  }

  private void report(String template, EmailReports.Kind kind) {
    var id = messageOf(template);
    reports.add(new EmailReports.Report(id, kind, "receipt"));
    worker(recording).readReports();
    assertThat(reports).isEmpty();
  }

  /** Another server with the same work. */
  private Reminders another() {
    return new Reminders(transactions, plans, reminderEmails, lifecycle, links, gate, clock);
  }

  /** As if a program had a mistake, or the database a fault. */
  private void failOn(String change, String table, String when) {
    helper.asAdministrator(
        """
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          AS $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER invented_failure BEFORE %s ON %s
          FOR EACH ROW WHEN (%s) EXECUTE FUNCTION transfers.invented_failure()\
        """
            .formatted(change, table, when));
  }

  private void failNoMore() {
    helper.asAdministrator("DROP FUNCTION IF EXISTS transfers.invented_failure CASCADE");
  }

  // DUE, OPENED_OR_NOT

  @ParameterizedTest
  @CsvSource({"false, false", "false, true", "true, false", "true, true"})
  void afterFiveDaysTheSameLinkComesAgain(boolean isOpened, boolean isUrgent) {
    var entry = entry("NSW");
    practices.confirmAddress(one, entry, MAILBOX);
    var which = send(one, entry, isUrgent);
    var first = SentEmails.all().getFirst();
    if (isOpened) {
      requests.enter(which.link());
    }
    assertThat(shown(which)).isEqualTo("0 4 2026-12-29 -");

    assertThat(remindedAt("2026-12-28T11:00")).isEmpty();
    assertThat(remindedAt("2026-12-29T08:59")).isEmpty();
    assertThat(made(which)).isEqualTo("0");
    var left = remindedAt(DUE);

    assertThat(left).hasSize(1);
    var email = left.getFirst();
    assertThat(email.to()).isEqualTo(which.address());
    assertThat(email.sender()).isEqualTo(first.sender());
    assertThat(email.from()).isEqualTo(first.from());
    assertThat(SentEmails.tokenIn(email)).isEqualTo(which.link().token());
    var reference = which.link().asked().reference();
    assertThat(email.subject())
        .isEqualTo(
            (isUrgent ? "Urgent: " : "")
                + "Reminder: records request from Invented Practice One (ref "
                + reference
                + ")");
    assertThat(email.text())
        .contains(
            isUrgent ? "Hello,\n\nUrgent: " : "Hello,\n\n" + (isOpened ? "You have" : "We sent"),
            "**If you charge a fee, the patient pays it, not us.**",
            VISITOR_ORIGIN + "/upload#" + which.link().token(),
            "type " + reference)
        .contains(isOpened ? "you can wait until any fee is paid" : "it hasn't been opened yet")
        .doesNotContain(isOpened ? "it hasn't been opened yet" : "You have opened");
    assertThat(email.subject() + email.text())
        .doesNotContain("Zebediah", "Quillfeather", "patient.example", "0455509876", "{");
    which.link().reopen().then().statusCode(200);

    assertThat(historyOf(which)).containsExactly(MADE.formatted(1));
    // Counted from the reminder, which is on a Tuesday, so the next one is due on a Sunday.
    assertThat(shown(which)).isEqualTo("1 4 2027-01-04 -");
    assertThat(Instant.parse(page(which).getString("sent.reminders.lastAt")))
        .isEqualTo(moment(DUE));
    assertThat(remindedAt("2026-12-29T11:29")).isEmpty();
    assertThat(remindedAt("2026-12-30T11:00")).isEmpty();
    assertThat(made(which)).isEqualTo("1");
  }

  /** The link stands in the email that leaves, and nowhere before or after. */
  @Test
  void theLinkStandsInNoTable() {
    var which = sent();
    at(DUE);
    reminders.runDue();
    var everything =
        """
        SELECT string_agg(t::text, ' ') FROM (SELECT t::text FROM core.email t
          UNION ALL SELECT t::text FROM transfers.request_reminder t
          UNION ALL SELECT t::text FROM core.history t) t\
        """;
    assertThat(ask(everything)).contains("{UPLOAD_LINK}").doesNotContain(which.link().token());
    SentEmails.clear();
    emails.sendDue();
    assertThat(left()).hasSize(1);
    assertThat(ask(everything))
        .doesNotContain(which.link().token())
        .doesNotContain("upload#", "UPLOAD_LINK");
  }

  // RUN_OUT

  /** Four, each on a weekday, and then it is said once that they have run out. */
  @Test
  void afterTheLastOneTheyRunOut() {
    var which = sent();
    var days = new ArrayList<String>();
    for (var day = LocalDate.of(2026, 12, 25);
        day.isBefore(LocalDate.of(2027, 1, 30));
        day = day.plusDays(1)) {
      if (!remindedAt(day + "T11:00").isEmpty()) {
        days.add(day.toString());
      }
      if (day.equals(LocalDate.of(2027, 1, 20))) {
        assertThat(shown(which)).isEqualTo("4 4 2027-01-25 LAST_SENT");
      }
    }
    assertThat(days).containsExactly("2026-12-29", "2027-01-04", "2027-01-11", "2027-01-18");
    assertThat(historyOf(which))
        .containsExactly(
            MADE.formatted(1), MADE.formatted(2), MADE.formatted(3), MADE.formatted(4), RAN_OUT);
    assertThat(shown(which)).isEqualTo("4 4 - RAN_OUT");
    // More of them later change nothing.
    set(Setting.REMINDERS, 10);
    assertThat(remindedAt("2027-02-10T11:00")).isEmpty();
    assertThat(shown(which)).isEqualTo("4 10 - RAN_OUT");
  }

  // WHEN, ZONES

  /** 11 am in Sydney is 8 am in Perth. */
  @Test
  void theMorningIsTheOneOfTheOldPractice() {
    var which = sent("WA");
    assertThat(remindedAt("2026-12-29T11:00")).isEmpty();
    assertThat(made(which)).isEqualTo("0");
    assertThat(remindedAt("2026-12-29T14:00")).hasSize(1);
  }

  /** Each mailbox has one minute, the same each day, and not all have the same one. */
  @Test
  void theyAreSpreadOverTheMorning() {
    var entries = new ArrayList<Sent>();
    for (var index = 0; index < 12; index++) {
      var entry = entry("NSW");
      practices.confirmAddress(one, entry, "desk" + index / 2 + "@middle.example");
      entries.add(send(one, entry, false));
    }
    assertThat(entries).hasSize(12);
    var minutes = new LinkedHashMap<String, List<Integer>>();
    for (var minute = 0; minute <= 120; minute++) {
      clock.stopAt(moment("2026-12-29T09:00").plus(Duration.ofMinutes(minute)));
      SentEmails.clear();
      reminders.runDue();
      emails.sendDue();
      for (var email : left()) {
        minutes.computeIfAbsent(email.to(), _ -> new ArrayList<>()).add(minute);
      }
    }
    assertThat(minutes).hasSize(6);
    assertThat(minutes.values())
        .allSatisfy(each -> {
          assertThat(each).hasSize(2);
          assertThat(each.getFirst()).isEqualTo(each.getLast()).isLessThan(120);
        });
    assertThat(minutes.values().stream().map(List::getFirst).distinct().count()).isGreaterThan(2);
  }

  // OPENED_MEANWHILE, CHANGES_LATE, NOT_NOW

  private enum Change {
    OPENED,
    REPLACED,
    STOPPED,
    CONFIRMED_AGAIN,
    WITHDRAWN,
    CLOSED,
    CANNOT_UPLOAD,
    REFUSED,
    BEING_CHECKED,
    RECEIVED
  }

  private void happens(Sent which, Change change) {
    switch (change) {
      case OPENED -> move(which, Status.OPENED);
      case REPLACED ->
          practices.replaceAddress(two, which.entry(), remember("new.desk@middle.example"));
      case STOPPED ->
          helper.asAdministrator(
              // Without the report that the database wants. That one is tested where an email comes
              // back.
              """
              SET LOCAL session_replication_role = replica;
              UPDATE transfers.directory_address SET problem = 'RETURNED' WHERE entry_id = '%s'\
              """
                  .formatted(which.entry()));
      // Somebody phoned there again after an email had come back, so the link of before is over.
      case CONFIRMED_AGAIN ->
          helper.asAdministrator(
              """
              SET LOCAL session_replication_role = replica;
              INSERT INTO transfers.renewed_mark (earlier_mark, later_mark)
                SELECT mark, gen_random_uuid() FROM transfers.directory_address WHERE entry_id = '%1$s';
              UPDATE transfers.directory_address SET mark = later_mark FROM transfers.renewed_mark
                WHERE entry_id = '%1$s' AND earlier_mark = mark\
              """
                  .formatted(which.entry()));
      case WITHDRAWN ->
          move(which.practice(), which.request(), Status.CLOSED, ClosedReason.WITHDRAWN);
      case CLOSED ->
          move(which.practice(), which.request(), Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
      case CANNOT_UPLOAD, REFUSED, BEING_CHECKED -> {
        move(which, Status.OPENED);
        move(which, Status.valueOf(change.name()));
      }
      case RECEIVED -> {
        happens(which, Change.BEING_CHECKED);
        move(which, Status.RECEIVED);
      }
    }
  }

  /** What was right when it was made says something wrong now. */
  @ParameterizedTest
  @EnumSource(Change.class)
  void whatHappensBeforeItLeavesStopsIt(Change change) {
    var which = sent();
    at(DUE);
    reminders.runDue();
    assertThat(counted(which)).isEqualTo("1");
    clock.forward(Duration.ofMinutes(1));
    happens(which, change);
    // An address changes for many Requests at once, so only the worker finds that one out.
    assertThat(counted(which)).isEqualTo(isAboutTheAddress(change) ? "1" : "0");
    SentEmails.clear();
    emails.sendDue();
    assertThat(left()).isEmpty();
    assertThat(counted(which)).isEqualTo("0");
    assertThat(historyOf(which)).containsExactly(MADE.formatted(1), NEVER_LEFT);
    assertThat(count("core.email WHERE template = 'REQUEST_REMINDER' AND state = 'WAITING'"))
        .isEqualTo("0");
    // Only an opened one is reminded again, with the other words, and never on the same day.
    assertThat(remindedAt("2026-12-29T11:20")).isEmpty();
    var next = remindedAt("2026-12-30T11:00");
    if (change == Change.OPENED) {
      assertThat(next).hasSize(1);
      assertThat(next.getFirst().text()).contains("You have opened our signed request");
      assertThat(shown(which)).startsWith("1 4 ");
    } else {
      assertThat(next).isEmpty();
      assertThat(made(which)).isEqualTo("1");
    }
  }

  @ParameterizedTest
  @EnumSource(value = Change.class, mode = EnumSource.Mode.EXCLUDE, names = "OPENED")
  void afterAnAnswerOrAnEndNoneIsMade(Change change) {
    var which = sent();
    clock.forward(Duration.ofDays(1));
    happens(which, change);
    for (var day : List.of(DUE, "2026-12-30T11:00", "2027-02-01T11:00")) {
      assertThat(remindedAt(day)).isEmpty();
    }
    assertThat(made(which)).isEqualTo("0");
    assertThat(historyOf(which)).isEmpty();
    assertThat(page(which).getString("sent.reminders.why"))
        .isEqualTo(isAboutTheAddress(change) ? "ADDRESS" : null);
  }

  private static boolean isAboutTheAddress(Change change) {
    return change == Change.REPLACED
        || change == Change.STOPPED
        || change == Change.CONFIRMED_AGAIN;
  }

  /** It is at the provider at this moment, so it counts, whatever its words say. */
  @Test
  void oneThatIsLeavingLeavesAndCounts() {
    var which = sent();
    at(DUE);
    reminders.runDue();
    SentEmails.clear();
    worker(
            email -> {
              move(which, Status.OPENED);
              return recording.send(email);
            })
        .sendDue();
    assertThat(left()).hasSize(1);
    assertThat(counted(which)).isEqualTo("1");
    assertThat(historyOf(which)).containsExactly(MADE.formatted(1));
    assertThat(shown(which)).isEqualTo("1 4 2027-01-04 -");
  }

  /**
   * While it was at the provider, nothing could remove it. When that fails, its words are wrong.
   * But it can have arrived, so it counts.
   */
  @Test
  void oneThatWasOpenedDuringAFailedTryNeverLeaves() {
    var which = sent();
    at(DUE);
    reminders.runDue();
    worker(
            email -> {
              move(which, Status.OPENED);
              throw new TemporarilyUnavailableException("invented");
            })
        .sendDue();
    assertThat(counted(which)).isEqualTo("1");
    SentEmails.clear();
    at("2026-12-29T11:50");
    emails.sendDue();
    assertThat(left()).isEmpty();
    assertThat(counted(which)).isEqualTo("1");
    assertThat(historyOf(which)).containsExactly(MADE.formatted(1), UNCLEAR);
  }

  /** The same when it is opened between two tries, which removes what waits. */
  @Test
  void oneThatIsOpenedAfterAFailedTryCounts() {
    var which = sent();
    at(DUE);
    reminders.runDue();
    worker(
            email -> {
              throw new TemporarilyUnavailableException("invented");
            })
        .sendDue();
    at("2026-12-29T11:50");
    move(which, Status.OPENED);
    assertThat(count("core.email WHERE template = 'REQUEST_REMINDER' AND state = 'WAITING'"))
        .isEqualTo("0");
    assertThat(counted(which)).isEqualTo("1");
    assertThat(historyOf(which)).containsExactly(MADE.formatted(1), UNCLEAR);
    assertThat(shown(which)).isEqualTo("1 4 2027-01-04 -");
  }

  /** By hand, because the page offers that only when this link is over already. */
  private void pending(Sent which, boolean isPending) {
    var at = "'" + moment("2026-12-29T12:00") + "'";
    helper.asAdministrator(
        """
        UPDATE transfers.request SET sending_at = %1$s, sending_by = %2$s, sending_to = %3$s,
          sending_next = %1$s WHERE id = '%4$s'\
        """
            .formatted(
                isPending ? at : "NULL",
                isPending ? "'" + practices.person(one, "STAFF").id() + "'" : "NULL",
                isPending ? "sent_to" : "NULL",
                which.request()));
  }

  /** Its link would end when the other sending leaves, and that can be undone. */
  @Test
  void whileAnotherSendingCanBeUndoneItWaits() {
    var which = sent();
    at(DUE);
    reminders.runDue();
    pending(which, true);
    SentEmails.clear();
    emails.sendDue();
    assertThat(left()).isEmpty();
    assertThat(counted(which)).isEqualTo("1");
    pending(which, false);
    at("2026-12-29T11:20");
    emails.sendDue();
    assertThat(left()).hasSize(1);
  }

  private void lock(Sent which, boolean isLocked) {
    helper.asAdministrator(
        (isLocked
                ? "UPDATE core.access_grant SET locked_at = '%s' WHERE id = '%s'"
                : "UPDATE core.access_grant SET locked_at = NULL, unlocked_at = '%s' WHERE id = '%s'")
            .formatted(clock.instant(), which.link().link()));
  }

  /** The morning after it is unlocked, and the time in between isn't added. */
  @Test
  void aLockedLinkMakesItWait() {
    var which = sent();
    lock(which, true);
    assertThat(remindedAt(DUE)).isEmpty();
    assertThat(shown(which)).isEqualTo("0 4 - LOCKED");
    lock(which, false);
    assertThat(shown(which)).isEqualTo("0 4 2026-12-29 -");
    assertThat(remindedAt("2026-12-30T11:00")).hasSize(1);
  }

  /** Whoever was checked once is still the one who asks. */
  @Test
  void aMissingCheckOfThePracticeStopsNothing() {
    sent();
    helper.asAdministrator(
        "UPDATE core.practice SET name = 'Another Bank', phone = '0299999999' WHERE id = '%s'"
            .formatted(one.id()));
    practices.switchOff(one);
    var left = remindedAt(DUE);
    assertThat(left).hasSize(1);
    assertThat(left.getFirst().sender().name()).isEqualTo("Invented Practice One, by FilesAcross");
    assertThat(left.getFirst().text()).contains("(02) 5550 1199").doesNotContain("Bank", "9999");
  }

  /** The email that brings the Request can wait too, and nobody is reminded of what never came. */
  @Test
  void whileTheFirstEmailWaitsNoneIsMade() {
    var which = sent();
    helper.asAdministrator(
        """
        UPDATE core.email SET state = 'WAITING', message_id = NULL, recipient = '%s', subject = 'A', body = 'A',
          sender_name = 'A', reply_to = 'a@clinic.example', due_at = '2027-06-01'
        WHERE template = 'REQUEST'\
        """
            .formatted(MAILBOX));
    assertThat(remindedAt(DUE)).isEmpty();
    assertThat(made(which)).isEqualTo("0");
  }

  // HOLD_OR_FROZEN

  /** Nothing leaves meanwhile, and what they lasted is added. Where both were, it counts once. */
  @Test
  void aHoldAndASuspensionAreAddedOnce() {
    var which = sent();
    held(which.entry(), "2026-12-26T07:00", "2026-12-26T19:00");
    suspended(moment("2026-12-26T04:00"), moment("2026-12-26T22:00"));
    at("2026-12-27T00:00");
    // 18 hours after 9 am on Tuesday, so in the night. With the 12 of the hold too, it would be in
    // the afternoon of Wednesday.
    assertThat(shown(which)).isEqualTo("0 4 2026-12-30 -");
    assertThat(remindedAt("2026-12-29T11:00")).isEmpty();
    assertThat(remindedAt("2026-12-30T11:00")).hasSize(1);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whileItIsHeldUpNothingLeaves(boolean isHold) {
    var which = sent();
    at("2026-12-29T09:00");
    if (isHold) {
      practices.proposeAddress(two, which.entry(), remember("other@middle.example"));
    } else {
      suspended(clock.instant(), null);
    }
    assertThat(remindedAt(DUE)).isEmpty();
    // A proposal that nobody decides ends by itself after three days.
    assertThat(remindedAt(isHold ? "2026-12-31T11:00" : "2027-01-05T11:00")).isEmpty();
    assertThat(made(which)).isEqualTo("0");
    if (isHold) {
      assertThat(shown(which)).isEqualTo("0 4 - ON_HOLD");
    }
  }

  /**
   * One that is made already waits, and leaves on the same morning or never. What is added to the
   * time of its link doesn't matter then.
   */
  @ParameterizedTest
  @CsvSource({
    "HOLD, true",
    "HOLD, false",
    "SUSPENSION, true",
    "SUSPENSION, false",
    "LOCK, true",
    "LOCK, false"
  })
  void oneThatIsMadeWaitsUntilNoon(String why, boolean isOverInTime) {
    var which = sent();
    at("2026-12-29T11:00");
    reminders.runDue();
    switch (why) {
      case "HOLD" -> practices.proposeAddress(two, which.entry(), remember("other@middle.example"));
      case "SUSPENSION" -> practices.suspend(one);
      default -> lock(which, true);
    }
    SentEmails.clear();
    emails.sendDue();
    assertThat(left()).isEmpty();
    assertThat(counted(which)).isEqualTo("1");

    at(isOverInTime ? "2026-12-29T11:59" : "2026-12-29T12:00");
    switch (why) {
      case "HOLD" -> practices.takeBackAddress(which.entry());
      case "SUSPENSION" ->
          helper.asAdministrator(
              "UPDATE core.practice SET status = 'ACTIVE' WHERE id = '%s'".formatted(one.id()));
      default -> lock(which, false);
    }
    emails.sendDue();
    assertThat(left()).hasSize(isOverInTime ? 1 : 0);
    assertThat(counted(which)).isEqualTo(isOverInTime ? "1" : "0");
  }

  /** The outbox adds every hold since the link was made to the end of an email, also this one. */
  @Test
  void aHoldOfTheWeekBeforeNeverMovesNoon() {
    var which = sent();
    held(which.entry(), "2026-12-24T14:00", "2026-12-26T14:00");
    at("2026-12-31T11:00");
    reminders.runDue();
    assertThat(counted(which)).isEqualTo("1");
    SentEmails.clear();
    at("2026-12-31T12:00");
    emails.sendDue();
    assertThat(left()).isEmpty();
    assertThat(counted(which)).isEqualTo("0");
    assertThat(remindedAt("2027-01-01T11:00")).hasSize(1);
  }

  // SERVER_OFF, CRASH

  /** Three fell due meanwhile, and one comes. */
  @ParameterizedTest
  @CsvSource({
    "2027-01-14T11:00, 2027-01-14T11:00",
    "2027-01-14T11:45, 2027-01-15T11:00",
    "2027-01-16T11:00, 2027-01-18T11:00",
    "2027-01-17T11:00, 2027-01-18T11:00"
  })
  void afterTheServerWasOffOneComes(String back, String comes) {
    var which = sent();
    var left = remindedAt(back);
    if (!back.equals(comes)) {
      assertThat(left).isEmpty();
      left = remindedAt(comes);
    }
    assertThat(left).hasSize(1);
    assertThat(remindedAt(comes)).isEmpty();
    clock.forward(Duration.ofMinutes(20));
    reminders.runDue();
    assertThat(made(which)).isEqualTo("1");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "INSERT | transfers.request_reminder | true",
        "INSERT | core.email | NEW.template = 'REQUEST_REMINDER'",
        "INSERT | core.history | NEW.type = 'REMINDER_MADE'"
      })
  void afterAFaultOneEmailLeaves(String change, String table, String when) {
    var which = sent();
    failOn(change, table, when);
    assertThat(remindedAt("2026-12-29T11:00")).isEmpty();
    assertThat(made(which)).isEqualTo("0");
    assertThat(historyOf(which)).isEmpty();
    failNoMore();
    assertThat(remindedAt("2026-12-29T11:01")).hasSize(1);
    assertThat(remindedAt("2026-12-29T11:02")).isEmpty();
    assertThat(historyOf(which)).containsExactly(MADE.formatted(1));
  }

  /** One that fails has its turn once, and the others go on. */
  @Test
  void oneThatFailsKeepsNobodyBack() {
    var which = sent();
    var entry = entry("NSW");
    practices.confirmAddress(one, entry, "other.desk@middle.example");
    send(one, entry, false);
    failOn(
        "INSERT", "transfers.request_reminder", "NEW.request_id = '%s'".formatted(which.request()));
    var left = remindedAt(DUE);
    assertThat(left).hasSize(1);
    assertThat(left.getFirst().to()).isEqualTo("other.desk@middle.example");
    assertThat(made(which)).isEqualTo("0");
  }

  /** No program can work with such a moment. */
  private void makeUnreadable(Sent which) {
    helper.asAdministrator(
        """
        UPDATE transfers.request SET remind_from = NULL WHERE id = '%1$s';
        UPDATE transfers.request_sending SET sent_at = '-infinity' WHERE request_id = '%1$s'\
        """
            .formatted(which.request()));
  }

  /** All of one practice are read at once, and when that fails, one after the other. */
  @Test
  void oneThatCannotBeReadKeepsNobodyBack() {
    var which = sent();
    var entry = entry("NSW");
    practices.confirmAddress(one, entry, "other.desk@middle.example");
    var other = send(one, entry, false);
    makeUnreadable(which);
    assertThat(remindedAt(DUE)).hasSize(1);
    assertThat(made(which)).isEqualTo("0");
    assertThat(made(other)).isEqualTo("1");
    assertThat(said("Request " + which.request() + " couldn't be looked at")).hasSize(1);
    assertThat(said("Request " + other.request())).isEmpty();
  }

  /** 201 of a practice that waits longer have waited longest, and one part of the list has 200. */
  @Test
  void theListGoesOnAfterItsFirstPart() {
    var which = sent();
    set(Setting.REMINDER_INTERVAL, 30);
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id, sent_to, sent_mark, remind_from)
        SELECT gen_random_uuid(), gen_random_uuid(), entry_id,
          overlay(translate(lpad(to_oct(n), 6, '0'), '01234567', 'CDFGHJKM') PLACING '-' FROM 4 FOR 0),
          status, status_since, created_at, practice_id, sent_to, sent_mark,
          remind_from - interval '1 day'
        FROM transfers.request, generate_series(1, 201) n WHERE id = '%s'\
        """
            .formatted(which.request()));
    var other = send(two, which.entry(), false);
    assertThat(remindedAt(DUE)).hasSize(1);
    assertThat(made(other)).isEqualTo("1");
  }

  @Test
  void twoServersMakeOne() throws Exception {
    var which = sent();
    at(DUE);
    Callable<Void> first =
        () -> {
          another().runDue();
          return null;
        };
    Callable<Void> second =
        () -> {
          another().runDue();
          return null;
        };
    for (var done : helper.whileLocked("SELECT 1 FROM core.practice FOR UPDATE", first, second)) {
      done.get();
    }
    assertThat(made(which)).isEqualTo("1");
    assertThat(said("couldn't be")).isEmpty();
    SentEmails.clear();
    emails.sendDue();
    assertThat(left()).hasSize(1);
    // And if both had missed it, the database would say no.
    assertThatThrownBy(() ->
            helper.asAdministrator(
                """
                INSERT INTO transfers.request_reminder (id, request_id, grant_id, number, was_opened,
                  made_at, made_on, practice_id)
                SELECT gen_random_uuid(), request_id, grant_id, 2, was_opened, made_at, made_on,
                  practice_id
                FROM transfers.request_reminder WHERE request_id = '%s'\
                """
                    .formatted(which.request())))
        .hasStackTraceContaining("request_reminder_once_a_day");
  }

  /** Two practices, whose locks have nothing to do with each other, write to the same mailbox. */
  @Test
  void theLastPlaceOfAMailboxIsGivenOnce() throws Exception {
    set(Setting.REMINDERS_PER_MORNING, 1);
    var entries = List.of(entry("NSW"), entry("NSW"));
    entries.forEach(entry -> practices.confirmAddress(one, entry, MAILBOX));
    var which = send(one, entries.getFirst(), false);
    var other = send(two, entries.getLast(), false);
    at(DUE);
    Callable<Void> run =
        () -> {
          another().runDue();
          return null;
        };
    // Each one begins with another Request, so both wait for the mailbox with a practice each.
    for (var done : helper.whileLocked(MAILBOX_LOCK, run, () -> beginsWith(other))) {
      done.get();
    }
    assertThat(counted(which) + counted(other)).isIn("10", "01");
    assertThat(said("couldn't be")).isEmpty();
  }

  private static final String MAILBOX_LOCK =
      "SELECT pg_advisory_xact_lock(hashtextextended('filesacross mailbox " + MAILBOX + "', 0))";

  /** Another server, which begins with this one, because it is urgent now. */
  private Void beginsWith(Sent which) {
    var server = another();
    helper.asAdministrator(
        "UPDATE transfers.request SET is_urgent = true, sent_urgent = true WHERE id = '%s'"
            .formatted(which.request()));
    server.runDue();
    return null;
  }

  /** It waits for the practice, and sees then that the Old Practice has answered. */
  @Test
  void anAnswerAtTheSameMomentComesFirst() throws Exception {
    var which = sent();
    move(which, Status.OPENED);
    at(DUE);
    helper.whileItChanges(
        """
        SELECT 1 FROM core.practice FOR UPDATE;
        UPDATE transfers.request SET status = 'REFUSED', status_since = now() WHERE id = '%s'\
        """
            .formatted(which.request()),
        () -> {
          reminders.runDue();
          return null;
        });
    assertThat(made(which)).isEqualTo("0");
  }

  /**
   * In the order in which everybody takes them. While it waits for one, it holds all before it and
   * none after it, so nobody can wait for it while it waits for them.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "core.practice",
        "the entry",
        "transfers.signing_pack",
        "transfers.request",
        "core.access_grant",
        "the mailbox"
      })
  void itTakesTheLocksInTheOrderOfEverybody(String waitsFor) throws Exception {
    var which = sent();
    var pack = "SELECT pack_id FROM transfers.request WHERE id = '%s'".formatted(which.request());
    var rows = new LinkedHashMap<String, String>();
    rows.put("core.practice", which.practice().id().toString());
    rows.put("transfers.signing_pack", ask(pack));
    rows.put("transfers.request", which.request());
    rows.put("core.access_grant", which.link().link());
    var tables = List.copyOf(rows.keySet());
    var lock = "SELECT 1 FROM %s WHERE id = '%s' FOR UPDATE";
    var ofEntry =
        "SELECT pg_advisory_xact_lock(hashtextextended('filesacross directory entry %s', 0))"
            .formatted(which.entry());
    var before =
        switch (waitsFor) {
          case "the entry" -> 1;
          case "the mailbox" -> tables.size();
          default -> tables.indexOf(waitsFor);
        };
    at(DUE);
    helper.whileOneWaits(
        switch (waitsFor) {
          case "the entry" -> ofEntry;
          case "the mailbox" -> MAILBOX_LOCK;
          default -> lock.formatted(waitsFor, rows.get(waitsFor));
        },
        () -> {
          reminders.runDue();
          return null;
        },
        () -> {
          var free =
              tables.stream()
                  .filter(table ->
                      !helper
                          .asAdministrator(lock.formatted(table, rows.get(table)) + " SKIP LOCKED")
                          .isEmpty())
                  .toList();
          var isItself = tables.contains(waitsFor);
          assertThat(free).isEqualTo(tables.subList(before + (isItself ? 1 : 0), tables.size()));
          // The two that are no rows: who has the practice alone has none of them yet.
          if (!waitsFor.equals("the entry") && !waitsFor.equals("the mailbox")) {
            assertThat(isFree(ofEntry)).isEqualTo(waitsFor.equals("core.practice"));
          }
          if (!waitsFor.equals("the mailbox")) {
            assertThat(isFree(MAILBOX_LOCK)).isTrue();
          }
          assertThat(made(which)).isEqualTo("0");
        });
    assertThat(made(which)).isEqualTo("1");
  }

  private boolean isFree(String lock) {
    return ask(lock.replace("pg_advisory_xact_lock", "pg_try_advisory_xact_lock")).startsWith("t");
  }

  /** The one under way is finished, and the next one stays due. */
  @Test
  void whenItIsToldToStopDuringARunItMakesNoOther() throws Exception {
    var which = sent();
    var entry = entry("NSW");
    practices.confirmAddress(one, entry, "other.desk@middle.example");
    var other = send(one, entry, false);
    at(DUE);
    var stopped = another();
    helper.whileOneWaits(
        "SELECT 1 FROM core.practice FOR UPDATE",
        () -> {
          stopped.runDue();
          return null;
        },
        stopped::stop);
    assertThat(made(which) + made(other)).isEqualTo("10");
    assertThat(remindedAt("2026-12-29T11:01")).hasSize(2);
    assertThat(made(which) + made(other)).isEqualTo("11");
  }

  @Test
  void whenItIsToldToStopItStops() {
    var which = sent();
    at(DUE);
    var stopped = another();
    stopped.stop();
    stopped.runDue();
    assertThat(made(which)).isEqualTo("0");
  }

  // SENT_AGAIN, BACK_TO_OPENED

  @Test
  void anotherSendingBeginsAgain() {
    var which = sent();
    assertThat(remindedAt(DUE)).hasSize(1);
    at("2026-12-29T15:00");
    practices.replaceAddress(two, which.entry(), remember("new.desk@middle.example"));
    press(one, which.request(), "send-again", "new.desk@middle.example", false);
    var again = opened(which.request(), which.link().asked().reference(), which.entry());
    assertThat(shown(which)).isEqualTo("0 4 2027-01-04 -");
    assertThat(remindedAt("2027-01-01T11:00")).isEmpty();
    var left = remindedAt("2027-01-04T11:00");
    assertThat(left).hasSize(1);
    assertThat(left.getFirst().to()).isEqualTo("new.desk@middle.example");
    assertThat(SentEmails.tokenIn(left.getFirst()))
        .isEqualTo(again.token())
        .isNotEqualTo(which.link().token());
    assertThat(shown(which)).isEqualTo("1 4 2027-01-11 -");
    assertThat(historyOf(which)).containsExactly(MADE.formatted(1), MADE.formatted(1));
  }

  /** The time begins again, and those that were sent count. */
  @Test
  void backToOpenedCountsFromThen() {
    var which = sent();
    requests.enter(which.link());
    assertThat(remindedAt(DUE)).hasSize(1);
    at("2026-12-31T10:00");
    move(which, Status.CANNOT_UPLOAD);
    assertThat(remindedAt("2027-01-06T11:00")).isEmpty();
    move(which, Status.OPENED);
    assertThat(shown(which)).isEqualTo("1 4 2027-01-11 -");
    assertThat(remindedAt("2027-01-08T11:00")).isEmpty();
    assertThat(remindedAt("2027-01-11T11:00")).hasSize(1);
    assertThat(historyOf(which)).containsExactly(MADE.formatted(1), MADE.formatted(2));
  }

  /** While files are checked, nobody is reminded. Once they came back, the whole time begins. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          ALL_REFUSED | The page behind this link shows you why. Please send them again.
          CANCELLED | and then took them back, so we don't have them.
          NOT_THEIRS | and then took them back, so we don't have them.
          """)
  void filesThatCameBackGiveTheWholeTimeAgain(String why, String says) {
    var which = sent();
    requests.enter(which.link());
    at("2026-12-28T15:00");
    move(which, Status.BEING_CHECKED);
    assertThat(remindedAt(DUE)).isEmpty();
    assertThat(remindedAt("2026-12-30T11:00")).isEmpty();
    helper.asAdministrator(
        """
        INSERT INTO transfers.delivery (id, practice_id, request_id, round, made_at, returned_at,
          returned_why)
        VALUES (gen_random_uuid(), '%1$s', '%2$s', 1, '%3$s', '%3$s', '%4$s')\
        """
            .formatted(which.practice().id(), which.request(), clock.instant(), why));
    move(which, Status.OPENED);
    assertThat(shown(which)).isEqualTo("0 4 2027-01-04 -");
    assertThat(remindedAt("2026-12-31T11:00")).isEmpty();
    var left = remindedAt("2027-01-04T11:00");
    assertThat(left).hasSize(1);
    assertThat(left.getFirst().text())
        .contains("You sent files for our signed request", says)
        .doesNotContain("You have opened our signed request");
    assertThat(left.getFirst().text().contains("shows you why"))
        .isEqualTo(why.equals("ALL_REFUSED"));
  }

  /** Opening it for the first time moves nothing, also when they have run out. */
  @Test
  void theFirstOpeningMovesNothing() {
    var which = sent();
    at("2026-12-28T15:00");
    requests.enter(which.link());
    assertThat(shown(which)).isEqualTo("0 4 2026-12-29 -");
    set(Setting.REMINDERS, 0);
    assertThat(remindedAt(DUE)).isEmpty();
    assertThat(shown(which)).isEqualTo("0 0 - TIME_OVER");
    move(which, Status.CANNOT_UPLOAD);
    set(Setting.REMINDERS, 4);
    move(which, Status.OPENED);
    assertThat(shown(which)).isEqualTo("0 4 2027-01-04 -");
  }

  // MANY

  /**
   * Three practices with ten Requests each, to ten entries with one mailbox. The three that were
   * sent last are urgent.
   */
  @Test
  void aMailboxGetsTenAMorning() {
    var three = practices.add(remember("Invented Practice Three"), remember("98999999903"));
    helper.asAdministrator(
        "UPDATE transfers.directory_call SET state = 'OVERTAKEN', ended_at = called_at"
            + " WHERE state = 'WAITING'");
    helper.asAdministrator("DELETE FROM transfers.address_change WHERE state = 'PENDING'");
    practices.checkCompletely(three, "0255501199");
    var entries = new ArrayList<UUID>();
    for (var index = 0; index < 10; index++) {
      var entry = entry("NSW");
      practices.confirmAddress(one, entry, MAILBOX);
      entries.add(entry);
    }
    var all = new ArrayList<Sent>();
    for (var entry : entries) {
      for (var practice : List.of(one, two, three)) {
        all.add(send(practice, entry, entry.equals(entries.getLast())));
      }
    }
    var urgent = all.subList(27, 30);

    var first = remindedAt(DUE);
    assertThat(first).hasSize(10);
    assertThat(first).filteredOn(email -> email.subject().startsWith("Urgent: ")).hasSize(3);
    assertThat(all.stream().filter(each -> made(each).equals("1")).toList())
        .containsExactlyElementsOf(Stream.concat(all.stream().limit(7), urgent.stream()).toList());
    assertThat(remindedAt("2026-12-29T11:29")).isEmpty();
    // Nobody learns why the others wait, or that others write to the same clinic.
    for (var waiting : List.of(all.get(7), all.get(8), all.get(9))) {
      assertThat(shown(waiting)).isEqualTo("0 4 2026-12-29 -");
      assertThat(historyOf(waiting)).isEmpty();
    }
    at("2026-12-29T13:00");
    assertThat(shown(all.get(7))).isEqualTo("0 4 2026-12-30 -");

    assertThat(remindedAt("2026-12-30T11:00")).hasSize(10);
    assertThat(remindedAt("2026-12-31T11:00")).hasSize(10);
    assertThat(all).allSatisfy(each -> assertThat(made(each)).isEqualTo("1"));
    assertThat(remindedAt("2027-01-01T11:00")).isEmpty();
  }

  /** One that never left makes room, and the Super Admin can change the number. */
  @Test
  void onlyWhatLeftCountsForAMailbox() {
    set(Setting.REMINDERS_PER_MORNING, 1);
    var entries = List.of(entry("NSW"), entry("NSW"));
    entries.forEach(entry -> practices.confirmAddress(one, entry, MAILBOX));
    var which = send(one, entries.getFirst(), false);
    var other = send(two, entries.getLast(), false);
    at(DUE);
    reminders.runDue();
    assertThat(made(which) + made(other)).isEqualTo("10");
    move(which, Status.OPENED);
    reminders.runDue();
    assertThat(counted(which) + counted(other)).isEqualTo("01");
  }

  // CODE_MEANWHILE

  /** 500 are about to leave, and somebody asks for a code when the first one does. */
  @Test
  void aCodeLeavesBeforeTheOthers() {
    var which = sent();
    var other = entry("NSW");
    practices.confirmAddress(one, other, "other.desk@middle.example");
    var visitor = send(one, other, false).link();
    at(DUE);
    reminders.runDue();
    helper.asAdministrator(
        """
        INSERT INTO transfers.request_reminder (id, request_id, grant_id, number, was_opened, made_at,
          made_on, practice_id)
        SELECT gen_random_uuid(), request_id, grant_id, 1, false, made_at, made_on + n, practice_id
        FROM transfers.request_reminder, generate_series(1, 500) n WHERE request_id = '%s';
        INSERT INTO core.email (id, template, about_id, grant_id, state, recipient, subject, body,
          sender_name, reply_to, valid_until, due_at, practice_id)
        SELECT gen_random_uuid(), 'REQUEST_REMINDER', m.id, m.grant_id, 'WAITING', '%s', 'Reminder: A',
          'A {UPLOAD_LINK}', 'A', 'a@clinic.example', '2030-01-01', '2026-12-28', m.practice_id
        FROM transfers.request_reminder m WHERE m.request_id = '%1$s'
          AND NOT EXISTS (SELECT FROM core.email e WHERE e.about_id = m.id)\
        """
            .formatted(which.request(), MAILBOX));
    var order = new ArrayList<String>();
    var workers = new ArrayList<EmailWorker>();
    workers.add(
        worker(email -> {
          order.add(email.subject());
          if (order.size() == 1) {
            visitor
                .post("/code", Map.of("token", visitor.token(), "codesSent", 0))
                .then()
                .statusCode(200);
          }
          if (order.size() == 12) {
            workers.getFirst().stop();
          }
          return "invented-" + order.size();
        }));
    workers.getFirst().sendDue();
    assertThat(order).hasSize(12);
    assertThat(order.subList(0, 6)).anyMatch(subject -> subject.startsWith("Your code"));
  }

  /** Also one for which nobody sits and waits, and which became due later. */
  @Test
  void everyOtherEmailLeavesBeforeAReminder() {
    sent();
    var other = entry("NSW");
    practices.confirmAddress(one, other, "other.desk@middle.example");
    var late = send(one, other, false);
    helper.asAdministrator(
        """
        UPDATE core.email SET state = 'WAITING', message_id = NULL, recipient = 'other.desk@middle.example',
          subject = 'The first one', body = 'A {UPLOAD_LINK}', sender_name = 'A',
          reply_to = 'a@clinic.example', due_at = '%s', valid_until = '2030-01-01'
        WHERE template = 'REQUEST' AND about_id = '%s'\
        """
            .formatted(moment("2026-12-29T11:05"), late.request()));
    at(DUE);
    reminders.runDue();
    at("2026-12-29T11:05");
    var order = new ArrayList<String>();
    worker(
            email -> {
              order.add(email.subject());
              return "invented-" + order.size();
            })
        .sendDue();
    assertThat(order).hasSize(2);
    assertThat(order.getFirst()).isEqualTo("The first one");
    assertThat(order.getLast()).startsWith("Reminder: ");
  }

  // NEVER_LEFT, CAME_BACK, KEY_GONE

  @Test
  void oneThatIsRefusedComesOnTheNextWeekday() {
    var which = sent();
    at(DUE);
    reminders.runDue();
    worker(
            email -> {
              throw new EmailRefusedException("invented");
            })
        .sendDue();
    assertThat(counted(which)).isEqualTo("0");
    assertThat(historyOf(which)).containsExactly(MADE.formatted(1), NEVER_LEFT);
    assertThat(shown(which)).isEqualTo("0 4 2026-12-30 -");
    assertThat(remindedAt("2026-12-29T11:10")).isEmpty();
    assertThat(remindedAt("2026-12-30T11:00")).hasSize(1);
    assertThat(shown(which)).startsWith("1 4 ");
  }

  /** The service can have taken each try although it didn't say so. So the reminder counts. */
  @Test
  void whileTheServiceIsAwayItWaitsUntilNoon() {
    var which = sent();
    at(DUE);
    reminders.runDue();
    assertThat(shown(which)).isEqualTo("0 4 - LEAVING");
    var away =
        worker(email -> {
          throw new TemporarilyUnavailableException("invented");
        });
    away.sendDue();
    at("2026-12-29T11:59");
    away.sendDue();
    assertThat(counted(which)).isEqualTo("1");
    SentEmails.clear();
    clock.forward(Duration.ofHours(1));
    emails.sendDue();
    assertThat(left()).isEmpty();
    assertThat(historyOf(which)).containsExactly(MADE.formatted(1), UNCLEAR);
    assertThat(counted(which)).isEqualTo("1");
    assertThat(shown(which)).isEqualTo("1 4 2027-01-04 -");
    assertThat(remindedAt("2026-12-30T11:00")).isEmpty();
    var next = remindedAt("2027-01-04T11:00");
    assertThat(next).hasSize(1);
    assertThat(historyOf(which)).last().isEqualTo(MADE.formatted(2));
  }

  /**
   * Nobody knows what went wrong, so it can have arrived. It also takes its place in the mailbox.
   */
  @Test
  void oneThatEndedInAnyOtherFaultCounts() {
    set(Setting.REMINDERS_PER_MORNING, 1);
    var entries = List.of(entry("NSW"), entry("NSW"));
    entries.forEach(entry -> practices.confirmAddress(one, entry, MAILBOX));
    var which = send(one, entries.getFirst(), false);
    var other = send(two, entries.getLast(), false);
    at(DUE);
    reminders.runDue();
    worker(
            email -> {
              throw new IllegalStateException("invented");
            })
        .sendDue();
    assertThat(counted(which)).isEqualTo("1");
    assertThat(historyOf(which)).containsExactly(MADE.formatted(1), UNCLEAR);
    assertThat(remindedAt("2026-12-29T11:10")).isEmpty();
    assertThat(made(other)).isEqualTo("0");
    assertThat(shown(which)).isEqualTo("1 4 2027-01-04 -");
  }

  /** The provider took it, and says later that it didn't even try. */
  @Test
  void oneThatWasNeverTriedDoesNotCount() {
    var which = sent();
    assertThat(remindedAt(DUE)).hasSize(1);
    report("REQUEST_REMINDER", EmailReports.Kind.NOT_TRIED);
    assertThat(counted(which)).isEqualTo("0");
    assertThat(historyOf(which)).containsExactly(MADE.formatted(1), NEVER_LEFT);
    assertThat(remindedAt("2026-12-30T11:00")).hasSize(1);
  }

  /** Also when only the reminder came back, and the first email arrived. */
  @ParameterizedTest
  @CsvSource({
    "RETURNED, RETURNED, SENT_EMAIL_CAME_BACK",
    "NO_MAILBOX, RETURNED, SENT_EMAIL_CAME_BACK",
    "COMPLAINT, COMPLAINT, SENT_EMAIL_MARKED_AS_SPAM"
  })
  void oneThatComesBackStopsTheAddress(EmailReports.Kind kind, String problem, String event) {
    var which = sent();
    assertThat(remindedAt(DUE)).hasSize(1);
    report("REQUEST_REMINDER", kind);
    assertThat(
            ask(
                "SELECT problem FROM transfers.directory_address WHERE entry_id = '%s'"
                    .formatted(which.entry())))
        .isEqualTo(problem);
    assertThat(
            count(
                "core.history WHERE type = '%s' AND subject_id = '%s'"
                    .formatted(event, which.request())))
        .isEqualTo("1");
    // It says that this was a reminder, and which one.
    assertThat(cameBack(which)).containsExactly(event + " {\"NUMBER\": 1}");
    var page = page(which);
    assertThat(page.getString("sent.reminders.why")).isEqualTo("ADDRESS");
    assertThat(page.getString("sent.addressNews")).isNotNull();
    assertThat(remindedAt("2027-01-04T11:00")).isEmpty();
    assertThat(made(which)).isEqualTo("1");
  }

  private List<String> cameBack(Sent which) {
    return helper.asAdministrator(
        """
        SELECT type || ' ' || details FROM core.history WHERE subject_id = '%s'
          AND type IN ('SENT_EMAIL_CAME_BACK', 'SENT_EMAIL_MARKED_AS_SPAM')\
        """
            .formatted(which.request()));
  }

  /** The Request went to another address since then, and that one is fine. */
  @Test
  void aReminderOfAnEarlierSendingStopsOnlyItsAddress() {
    var which = sent();
    assertThat(remindedAt(DUE)).hasSize(1);
    var old = messageOf("REQUEST_REMINDER");
    at("2026-12-29T15:00");
    practices.replaceAddress(two, which.entry(), remember("new.desk@middle.example"));
    press(one, which.request(), "send-again", "new.desk@middle.example", false);
    reports.add(new EmailReports.Report(old, EmailReports.Kind.RETURNED, "receipt"));
    worker(recording).readReports();
    assertThat(cameBack(which))
        .containsExactly("SENT_EMAIL_CAME_BACK {\"CHOICE\": \"EARLIER\", \"NUMBER\": 1}");
    assertThat(problems(which.entry())).isEqualTo("-");
    assertThat(shown(which)).startsWith("0 4 2027-01-04 ");
  }

  private String problems(UUID entry) {
    return ask(
        "SELECT coalesce(problem, '-') FROM transfers.directory_address WHERE entry_id = '%s'"
            .formatted(entry));
  }

  /**
   * Somebody confirmed the same mailbox for another entry after the Request had left. The reminder
   * came later, so its report is about that confirmation too.
   */
  @Test
  void theMomentOfTheReminderCountsForItsReport() {
    var which = sent();
    clock.forward(Duration.ofDays(1));
    var second = entry("NSW");
    practices.confirmAddress(two, second, MAILBOX);
    assertThat(remindedAt(DUE)).hasSize(1);
    practices.replaceAddress(two, which.entry(), remember("new.desk@middle.example"));
    report("REQUEST_REMINDER", EmailReports.Kind.RETURNED);
    assertThat(problems(second)).isEqualTo("RETURNED");
    assertThat(problems(which.entry())).isEqualTo("-");
  }

  private void loseTheKey(Sent which) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE core.access_grant SET key_version = 9 WHERE id = '%s'\
        """
            .formatted(which.link().link()));
  }

  private void bringBackTheKey(Sent which) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE core.access_grant SET key_version = 1 WHERE id = '%s'\
        """
            .formatted(which.link().link()));
  }

  /**
   * The server has other keys now, and this link was made with one that is gone. That is said once,
   * where somebody can bring it back, and the practice phones. With the key, they go on.
   */
  @Test
  void withoutTheKeyOfTheLinkNoneIsMade() {
    var which = sent();
    loseTheKey(which);
    assertThat(shown(which)).isEqualTo("0 4 - NOT_POSSIBLE");
    assertThat(remindedAt("2026-12-28T11:00")).isEmpty();
    assertThat(said("can't be reminded")).isEmpty();
    assertThat(historyOf(which)).isEmpty();

    assertThat(remindedAt(DUE)).isEmpty();
    assertThat(remindedAt("2026-12-29T11:01")).isEmpty();
    assertThat(remindedAt("2026-12-30T11:00")).isEmpty();
    assertThat(made(which)).isEqualTo("0");
    assertThat(said("can't be reminded"))
        .singleElement()
        .asString()
        .contains("Request " + which.request())
        .doesNotContain(which.link().token(), which.address());
    assertThat(historyOf(which)).isEmpty();
    assertThat(shown(which)).isEqualTo("0 4 - NOT_POSSIBLE");

    bringBackTheKey(which);
    assertThat(remindedAt("2026-12-31T11:00")).hasSize(1);
    assertThat(historyOf(which)).containsExactly(MADE.formatted(1));
  }

  /** Nobody brought it back in time, so another one wouldn't help any more. */
  @Test
  void withoutTheKeyTheyRunOutWhenTheLinkEndsSoon() {
    set(Setting.UPLOAD_LINK, 14);
    var which = sent();
    loseTheKey(which);
    assertThat(remindedAt("2027-01-04T11:00")).isEmpty();
    assertThat(historyOf(which)).isEmpty();
    assertThat(remindedAt("2027-01-06T11:00")).isEmpty();
    assertThat(remindedAt("2027-01-07T11:00")).isEmpty();
    assertThat(historyOf(which)).containsExactly(RAN_OUT);
    assertThat(shown(which)).isEqualTo("0 4 - RAN_OUT");
    assertThat(made(which)).isEqualTo("0");
  }

  /** Then no reminder was due, so nobody has to bring a key back. */
  @ParameterizedTest
  @ValueSource(strings = {"NONE_WANTED", "LAST_SENT", "LINK_OVER"})
  void aMissingKeyIsNoErrorWhenNothingNeedsIt(String why) {
    var which = sent();
    var day = "2027-01-04T11:00";
    if (why.equals("LAST_SENT")) {
      assertThat(remindedAt(DUE)).hasSize(1);
      set(Setting.REMINDERS, 1);
    } else {
      day = DUE;
      if (why.equals("NONE_WANTED")) {
        set(Setting.REMINDERS, 0);
      } else {
        endLinkAt(which, "2026-12-28T11:00");
      }
    }
    loseTheKey(which);
    assertThat(remindedAt(day)).isEmpty();
    assertThat(said("can't be reminded")).isEmpty();
    if (why.equals("LINK_OVER")) {
      // The Request closes by itself, so nobody hears that no more reminders come.
      assertThat(historyOf(which)).isEmpty();
      return;
    }
    assertThat(historyOf(which)).last().isEqualTo(why.equals("NONE_WANTED") ? TIME_OVER : RAN_OUT);
  }

  // The time of the link

  private void endLinkAt(Sent which, String local) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE core.access_grant SET expires_at = '%s' WHERE id = '%s'\
        """
            .formatted(moment(local), which.link().link()));
  }

  /** 14 days for the link, and a reminder every 5 days: only two of the four still help. */
  @Test
  void noneLeavesShortlyBeforeTheLinkEnds() {
    set(Setting.UPLOAD_LINK, 14);
    var which = sent();
    assertThat(shown(which)).isEqualTo("0 4 2026-12-29 -");
    assertThat(remindedAt(DUE)).hasSize(1);
    assertThat(shown(which)).isEqualTo("1 4 2027-01-04 -");
    assertThat(remindedAt("2027-01-04T11:00")).hasSize(1);
    assertThat(shown(which)).isEqualTo("2 4 2027-01-11 LAST_SENT");
    assertThat(remindedAt("2027-01-08T11:00")).isEmpty();
    assertThat(shown(which)).isEqualTo("2 4 - LINK_OVER");
    assertThat(remindedAt("2027-01-11T11:00")).isEmpty();
    assertThat(remindedAt("2027-01-12T11:00")).isEmpty();
    // Nobody has to do anything about it: the clean-up closes the Request.
    assertThat(shown(which)).isEqualTo("2 4 - LINK_OVER");
    assertThat(historyOf(which)).containsExactly(MADE.formatted(1), MADE.formatted(2));
  }

  @Test
  void anIntervalLongerThanTheLinkBringsNone() {
    set(Setting.UPLOAD_LINK, 14);
    set(Setting.REMINDER_INTERVAL, 30);
    var which = sent();
    assertThat(shown(which)).isEqualTo("0 4 2027-01-25 LAST_SENT");
    assertThat(remindedAt("2027-01-08T11:00")).isEmpty();
    assertThat(shown(which)).isEqualTo("0 4 - LINK_OVER");
    assertThat(remindedAt("2027-01-25T11:00")).isEmpty();
    assertThat(historyOf(which)).isEmpty();
    assertThat(made(which)).isEqualTo("0");
  }

  /** Two days after noon. */
  @ParameterizedTest
  @CsvSource({"2026-12-31T12:00:00, true", "2026-12-31T11:59:59, false"})
  void theOldPracticeHasTwoDaysAfterEachReminder(String linkEnds, boolean isMade) {
    var which = sent();
    endLinkAt(which, linkEnds);
    assertThat(shown(which)).isEqualTo("0 4 2026-12-29 " + (isMade ? "-" : "LAST_SENT"));
    assertThat(remindedAt(DUE)).hasSize(isMade ? 1 : 0);
    assertThat(historyOf(which)).containsExactly(isMade ? MADE.formatted(1) : RAN_OUT);
  }

  @Test
  void oneWhoseLinkEndsTooSoonNeverLeaves() {
    var which = sent();
    at(DUE);
    reminders.runDue();
    endLinkAt(which, "2026-12-31T11:59:59");
    SentEmails.clear();
    emails.sendDue();
    assertThat(left()).isEmpty();
    assertThat(historyOf(which)).containsExactly(MADE.formatted(1), NEVER_LEFT);
  }

  // The first email never arrived

  private void firstEmailIs(String state) {
    helper.asAdministrator(
        state.equals("FAILED")
            ? "UPDATE core.email SET state = 'FAILED', tries = 1, refused_tries = 1,"
                + " message_id = NULL WHERE template = 'REQUEST'"
            : "UPDATE core.email SET report = '%s' WHERE template = 'REQUEST'".formatted(state));
  }

  /** What the page says about the emails, and on which day a reminder was the first to arrive. */
  private String emailOf(Sent which) {
    var page = page(which);
    var staff = practices.person(which.practice(), "STAFF");
    var list =
        postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/requests/list".formatted(which.practice().id()),
            Map.of("list", "OPEN"));
    list.then().statusCode(200);
    var inList =
        list.jsonPath()
            .getString("requests.find { it.id == '%s' }.emailState".formatted(which.request()));
    assertThat(inList).isEqualTo(page.getString("sent.emailState"));
    return inList + " " + page.getString("sent.remindedOn");
  }

  @ParameterizedTest
  @ValueSource(strings = {"FAILED", "NOT_TRIED"})
  void theNewestReminderSaysWhetherAnythingArrived(String state) {
    var which = sent();
    firstEmailIs(state);
    assertThat(emailOf(which)).isEqualTo(state + " null");
    at(DUE);
    reminders.runDue();
    assertThat(emailOf(which)).isEqualTo(state + " null");
    emails.sendDue();
    assertThat(emailOf(which)).isEqualTo("SENT 2026-12-29");
    report("REQUEST_REMINDER", EmailReports.Kind.DELIVERED);
    assertThat(emailOf(which)).isEqualTo("DELIVERED 2026-12-29");
  }

  @ParameterizedTest
  @EnumSource(
      value = EmailReports.Kind.class,
      names = {"NOT_TRIED", "RETURNED", "COMPLAINT"})
  void aReminderThatFailedTooSaysNothingNew(EmailReports.Kind kind) {
    var which = sent();
    firstEmailIs("FAILED");
    assertThat(remindedAt(DUE)).hasSize(1);
    report("REQUEST_REMINDER", kind);
    assertThat(emailOf(which)).isEqualTo("FAILED null");
  }

  @Test
  void aFirstEmailThatArrivedStaysTheOneThatCounts() {
    var which = sent();
    firstEmailIs("DELIVERED");
    assertThat(remindedAt(DUE)).hasSize(1);
    assertThat(emailOf(which)).isEqualTo("DELIVERED null");
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2})
  void aPracticeThatTakesUsbSticksSaysNothingAboutThem(int choice) {
    set(Setting.NO_USB_STICKS, choice);
    sent();
    var text = remindedAt(DUE).getFirst().text();
    assertThat(text.contains("Please don't post a USB stick.")).isEqualTo(choice == 1);
    assertThat(text.contains("USB")).isEqualTo(choice == 1);
    assertThat(text).doesNotContain("\n\n\n");
  }

  /**
   * No program deletes a Request that was sent. When one does, nothing of a reminder may stay: its
   * email is about the reminder, and goes with the link in it.
   */
  @Test
  void nothingOfAReminderStaysWithoutItsRequest() {
    var which = sent();
    assertThat(remindedAt(DUE)).hasSize(1);
    var emailsOfIt =
        "core.email WHERE grant_id = '%s' OR about_id NOT IN (SELECT id FROM transfers.request)"
            .formatted(which.link().link());
    assertThat(count(emailsOfIt)).isEqualTo("2");
    helper.asAdministrator(
        "DELETE FROM core.access_grant WHERE subject_id = '%s'".formatted(which.request()));
    assertThat(count(emailsOfIt)).isEqualTo("0");
    assertThat(made(which)).isEqualTo("0");
  }

  /** What only a mistake in a program could write. */
  @Test
  void theDatabaseRefusesASecondEmail() {
    sent();
    assertThat(remindedAt(DUE)).hasSize(1);
    var copy =
        """
        INSERT INTO core.email (id, template, about_id, grant_id, state, message_id, valid_until,
          due_at, practice_id)
        SELECT gen_random_uuid(), template, %s, %s, state, 'invented-second', valid_until, due_at,
          practice_id FROM core.email WHERE template = '%s'\
        """;
    assertRefused(
        copy.formatted("about_id", "grant_id", "REQUEST"), "email_one_request_for_a_grant");
    assertRefused(
        copy.formatted("about_id", "grant_id", "REQUEST_REMINDER"), "email_one_for_a_reminder");
    assertRefused(
        copy.formatted("gen_random_uuid()", "NULL", "REQUEST_REMINDER"), "email_grant_check");
  }

  private void assertRefused(String sql, String constraint) {
    assertThatThrownBy(() -> helper.asAdministrator(sql)).hasStackTraceContaining(constraint);
  }

  // SETTING, ZERO

  @Test
  void anotherIntervalCountsAtOnce() {
    var which = sent();
    set(Setting.REMINDER_INTERVAL, 14);
    assertThat(shown(which)).isEqualTo("0 4 2027-01-07 -");
    assertThat(remindedAt(DUE)).isEmpty();
    set(Setting.REMINDER_INTERVAL, 2);
    assertThat(remindedAt(DUE)).hasSize(1);
    assertThat(shown(which)).isEqualTo("1 4 2026-12-31 -");
    assertThat(remindedAt("2026-12-31T11:00")).hasSize(1);
  }

  /** As a Practice Admin does it on the page. */
  @Test
  void whatThePracticeSavesMovesTheNextOne() {
    var which = sent();
    var admin = practices.person(one, "PRACTICE_ADMIN");
    postIn(
            practices.sessionOf(admin),
            "/api/staff/practices/%s/settings".formatted(one.id()),
            Map.of(
                "setting",
                Setting.REMINDER_INTERVAL.name(),
                "value",
                14,
                "seenValue",
                Setting.REMINDER_INTERVAL.startingValue(),
                "seenSource",
                "STARTING_VALUE",
                "pressedBy",
                admin.email()))
        .then()
        .statusCode(200);
    assertThat(shown(which)).isEqualTo("0 4 2027-01-07 -");
    assertThat(remindedAt(DUE)).isEmpty();
    assertThat(remindedAt("2027-01-07T11:00")).hasSize(1);
  }

  /** Also on a morning on which it was looked at already, and wasn't due. */
  @Test
  void aShorterIntervalCountsOnTheSameMorning() {
    var which = sent();
    set(Setting.REMINDER_INTERVAL, 14);
    assertThat(remindedAt("2026-12-29T10:55")).isEmpty();
    set(Setting.REMINDER_INTERVAL, 5);
    assertThat(remindedAt(DUE)).hasSize(1);
    assertThat(made(which)).isEqualTo("1");
  }

  /** One that isn't due today is worked out once a day, because there can be thousands. */
  @Test
  void oneThatWaitsLongerIsLookedAtOnceADay() {
    var which = sent();
    var words = "Request " + which.request() + " couldn't be looked at";
    assertThat(remindedAt("2026-12-28T11:00")).isEmpty();
    makeUnreadable(which);
    assertThat(remindedAt("2026-12-28T11:01")).isEmpty();
    assertThat(said(words)).isEmpty();
    assertThat(remindedAt(DUE)).isEmpty();
    assertThat(said(words)).hasSize(1);
  }

  /** Fewer than were sent already: it has run out, five days after the last one. */
  @Test
  void fewerThanWereSentMeansRunOut() {
    var which = sent();
    assertThat(remindedAt(DUE)).hasSize(1);
    assertThat(remindedAt("2027-01-04T11:00")).hasSize(1);
    set(Setting.REMINDERS, 1);
    assertThat(shown(which)).isEqualTo("2 1 2027-01-11 LAST_SENT");
    assertThat(remindedAt("2027-01-08T11:00")).isEmpty();
    assertThat(historyOf(which)).hasSize(2);
    assertThat(remindedAt("2027-01-11T11:00")).isEmpty();
    assertThat(historyOf(which)).hasSize(3).last().isEqualTo(RAN_OUT);
  }

  @Test
  void withNoneItRunsOutAfterOneInterval() {
    var which = sent();
    set(Setting.REMINDERS, 0);
    assertThat(shown(which)).isEqualTo("0 0 - NONE_WANTED");
    assertThat(remindedAt("2026-12-28T11:00")).isEmpty();
    assertThat(historyOf(which)).isEmpty();
    assertThat(remindedAt(DUE)).isEmpty();
    assertThat(remindedAt("2026-12-30T11:00")).isEmpty();
    assertThat(historyOf(which)).containsExactly(TIME_OVER);
    assertThat(made(which)).isEqualTo("0");
    assertThat(shown(which)).isEqualTo("0 0 - TIME_OVER");
    // More of them later change nothing.
    set(Setting.REMINDERS, 4);
    assertThat(remindedAt("2026-12-31T11:00")).isEmpty();
    assertThat(shown(which)).isEqualTo("0 4 - RAN_OUT");
  }

  @Test
  void theHourIsASettingToo() {
    sent();
    set(Setting.REMINDER_HOUR, 11);
    assertThat(remindedAt("2026-12-29T10:59")).isEmpty();
    assertThat(remindedAt("2026-12-29T11:15")).hasSize(1);
  }

  // The release before

  /** It wrote no moment to count from, so the one of the sending counts, also after an opening. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aRequestOfTheReleaseBeforeIsRemindedToo(boolean isOpened) {
    var which = sent();
    var empty = "UPDATE transfers.request SET remind_from = NULL";
    helper.asAdministrator(empty);
    assertThat(shown(which)).isEqualTo("0 4 2026-12-29 -");
    if (isOpened) {
      at("2026-12-28T15:00");
      move(which, Status.OPENED);
      helper.asAdministrator(empty);
    }
    assertThat(shown(which)).isEqualTo("0 4 2026-12-29 -");
    assertThat(remindedAt(DUE)).hasSize(1);
  }

  /** It sent the Request again and left what this release had written before. */
  @Test
  void whatIsOlderThanTheLastSendingNeverCounts() {
    var which = sent();
    helper.asAdministrator(
        "UPDATE transfers.request SET remind_from = '%1$s', reminders_ran_out_at = '%1$s'"
            .formatted(moment("2026-12-20T11:00")));
    assertThat(shown(which)).isEqualTo("0 4 2026-12-29 -");
    assertThat(remindedAt("2026-12-28T11:00")).isEmpty();
    // Nobody even has to look at it before that.
    assertThat(
            count(
                """
                transfers.find_requests_to_remind(ARRAY['NSW'], ARRAY['2026-12-28'::date], ARRAY[120],
                  120, '%s', ARRAY[]::uuid[], 10)\
                """
                    .formatted(moment("2026-12-24T00:00"))))
        .isEqualTo("0");
    assertThat(remindedAt(DUE)).hasSize(1);
  }

  /** What is newer counts, as always. */
  @Test
  void oneThatRanOutSinceTheLastSendingStaysSo() {
    var which = sent();
    helper.asAdministrator(
        "UPDATE transfers.request SET reminders_ran_out_at = '%s'"
            .formatted(moment("2026-12-28T11:00")));
    assertThat(shown(which)).isEqualTo("0 4 - RAN_OUT");
    assertThat(remindedAt(DUE)).isEmpty();
  }

  /** Nobody who helps the practice sees them, and no other practice does. */
  @Test
  void onlyThePracticeSeesItsReminders() {
    sent();
    assertThat(remindedAt(DUE)).hasSize(1);
    assertThat(rowsFor(PracticeScope.of(one.id()))).isEqualTo(1);
    for (var scope :
        List.of(PracticeScope.of(two.id()), PracticeScope.NONE, PracticeScope.PLATFORM)) {
      assertThat(rowsFor(scope)).isZero();
    }
  }

  private int rowsFor(PracticeScope scope) {
    return transactions.run(
        scope,
        connection -> {
          try (var statement = connection.createStatement();
              var answer =
                  statement.executeQuery(
                      "SELECT count(*) FROM transfers.request_reminder"
                          + " WHERE never_left_at IS NULL")) {
            answer.next();
            return answer.getInt(1);
          }
        });
  }
}
