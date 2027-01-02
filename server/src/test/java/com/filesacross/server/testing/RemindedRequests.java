package com.filesacross.server.testing;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.core.settings.Setting;
import com.filesacross.server.testing.OpenedRequests.Asked;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.ReminderEmails;
import com.filesacross.transfers.requests.ReminderPlans;
import com.filesacross.transfers.requests.Reminders;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Sendings;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Requests that were sent on Thursday 24 December 2026, their days and their reminders, for a pause
 * and for a day that the Old Practice chooses. Nothing else is there, and without anything else the
 * first reminder comes on Tuesday 29 December.
 */
@ApplicationScoped
public class RemindedRequests {

  public static final ZoneId SYDNEY = ZoneId.of("Australia/Sydney");
  public static final String MAILBOX = "desk@middle.example";

  /** One Request that an Old Practice has. */
  public record Sent(Practice practice, UUID entry, String request, String address, Opened link) {}

  private final SignInHelper helper;
  private final TestClock clock;
  private final TwoPractices practices;
  private final OpenedRequests requests;
  private final Transactions transactions;
  private final RequestLifecycle lifecycle;
  private final Reminders reminders;
  private final ReminderPlans plans;
  private final ReminderEmails reminderEmails;
  private final EmailWorker emails;
  private final PersonEmails people;
  private final Sendings sendings;
  private final UploadLinks links;
  private final Gate gate;
  private final CleanUp cleanUp;

  private Practice one;
  private Practice two;
  private int number;

  RemindedRequests(
      SignInHelper helper,
      Clock clock,
      TwoPractices practices,
      OpenedRequests requests,
      Transactions transactions,
      RequestLifecycle lifecycle,
      Reminders reminders,
      ReminderPlans plans,
      ReminderEmails reminderEmails,
      EmailWorker emails,
      PersonEmails people,
      Sendings sendings,
      UploadLinks links,
      Gate gate,
      CleanUp cleanUp) {
    this.helper = helper;
    this.clock = (TestClock) clock;
    this.practices = practices;
    this.requests = requests;
    this.transactions = transactions;
    this.lifecycle = lifecycle;
    this.reminders = reminders;
    this.plans = plans;
    this.reminderEmails = reminderEmails;
    this.emails = emails;
    this.people = people;
    this.sendings = sendings;
    this.links = links;
    this.gate = gate;
    this.cleanUp = cleanUp;
  }

  /** Two practices with a Signed Form each. */
  public void begin() {
    helper.startEmpty();
    var both = practices.add();
    one = both.one();
    two = both.other();
    practices.nothingIsSigned();
    for (var practice : List.of(one, two)) {
      practices.checkCompletely(practice, "0255501199");
    }
    helper.asAdministrator("DELETE FROM core.email");
    helper.asAdministrator("TRUNCATE core.history");
    number = 0;
  }

  public Practice one() {
    return one;
  }

  public Practice two() {
    return two;
  }

  public String ask(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  // What is there

  public UUID entry(String state) {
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

  /** The usual one: at an Old Practice in New South Wales, from the first practice. */
  public Sent sent() {
    return sent("NSW");
  }

  public Sent sent(String state) {
    var entry = entry(state);
    practices.confirmAddress(one, entry, MAILBOX);
    return send(one, entry);
  }

  /** The same, and somebody there has it open. */
  public Sent opened() {
    return opened("NSW");
  }

  public Sent opened(String state) {
    var which = sent(state);
    requests.enter(which.link());
    return which;
  }

  /** In another browser, because the time of the first one is over. */
  public void openAgain(Sent which) {
    which.link().cookies().clear();
    requests.enter(which.link());
  }

  /** Its address is confirmed. */
  public Sent send(Practice practice, UUID entry) {
    var ready = ready(practice, entry);
    press(practice, ready.request(), "send", ready.address()).then().statusCode(204);
    return leavesAgain(ready);
  }

  /** The seconds to undo it pass, and it leaves with a new link. */
  public Sent leavesAgain(Sent which) {
    return new Sent(
        which.practice(),
        which.entry(),
        which.request(),
        which.address(),
        leaves(which.request(), which.link().asked().reference(), which.entry()));
  }

  /** The usual one, which nobody has sent yet. Its link is none. */
  public Sent ready() {
    var entry = entry("NSW");
    practices.confirmAddress(one, entry, MAILBOX);
    return ready(one, entry);
  }

  private Sent ready(Practice practice, UUID entry) {
    number++;
    var reference = new StringBuilder();
    Integer.toString(512 + number, 8)
        .chars()
        .map(digit -> digit + 2)
        .forEach(digit -> reference.append((char) digit));
    reference.append("2222").setLength(6);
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
    var address =
        ask(
            "SELECT address FROM transfers.directory_address WHERE entry_id = '%s'"
                .formatted(entry));
    var asked = new Asked(entry, "Middle Clinic", "Dubbo", "0255501010", reference.toString());
    return new Sent(
        practice,
        entry,
        request,
        address,
        new Opened(asked, request, null, null, new LinkedHashMap<>()));
  }

  /** Staff press "Send again", and it leaves with a new link. */
  public Sent sendAgain(Sent which) {
    press(which.practice(), which.request(), "send-again", which.address()).then().statusCode(204);
    return leavesAgain(which);
  }

  /** Somebody can still undo it. */
  public Response press(Practice practice, String request, String what, String address) {
    var staff = practices.person(practice, "STAFF");
    var version =
        ask("SELECT sending_version FROM transfers.request WHERE id = '%s'".formatted(request));
    return postIn(
        practices.sessionOf(staff),
        "/api/staff/practices/%s/requests/%s/%s".formatted(practice.id(), request, what),
        Map.of(
            "pressedBy",
            staff.email(),
            "address",
            address,
            "urgent",
            false,
            "version",
            Integer.parseInt(version)));
  }

  private Opened leaves(String request, String reference, UUID entry) {
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    SentEmails.clear();
    people.sendOthers();
    var token = remember(SentEmails.tokenIn(people.others().getFirst()));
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

  public void move(Practice practice, String request, Status to, ClosedReason why) {
    transactions.run(
        PracticeScope.of(practice.id()),
        connection -> {
          lifecycle.change(connection, Actor.VISITOR, UUID.fromString(request), to, why);
          return null;
        });
  }

  public void move(Sent which, Status to) {
    move(which.practice(), which.request(), to, null);
  }

  public void set(Setting setting, int value) {
    helper.asAdministrator(
        setting.changedBy() == Setting.ChangedBy.PRACTICE_ADMIN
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

  /** A suspension that is over. */
  public void suspended(String began, String ended) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        INSERT INTO core.practice_stop (id, practice_id, kind, reason, started_at, started_by,
          ended_at, ended_by)
        VALUES (gen_random_uuid(), '%s', 'SUSPENDED', 'Invented', '%s', gen_random_uuid(), '%s',
          gen_random_uuid())\
        """
            .formatted(one.id(), moment(began), moment(ended)));
  }

  /** Somebody wanted to replace the address, and took that back. */
  public void held(UUID entry, String began, String ended) {
    at(began);
    practices.proposeAddress(two, entry, remember("other@middle.example"));
    at(ended);
    practices.takeBackAddress(entry);
  }

  /** Behind the back of the database, which refuses it. */
  public void endLinkAt(Sent which, String local) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE core.access_grant SET expires_at = '%s' WHERE id = '%s'\
        """
            .formatted(moment(local), which.link().link()));
  }

  // The time

  /** By the clock in Sydney. */
  public static Instant moment(String local) {
    return LocalDateTime.parse(local).atZone(SYDNEY).toInstant();
  }

  public void at(String local) {
    clock.stopAt(moment(local));
  }

  // The reminders

  /** The job, and then the emails. Gives the reminders that left. */
  public List<Email> remindedAt(String local) {
    at(local);
    SentEmails.clear();
    reminders.runDue();
    emails.sendDue();
    return SentEmails.all().stream()
        .filter(email -> email.subject().contains("Reminder: "))
        .toList();
  }

  /**
   * On which of these days one leaves, when the job runs once at 11 am. The last one counts too.
   */
  public List<String> daysOfReminders(String from, String to) {
    return LocalDate.parse(from)
        .datesUntil(LocalDate.parse(to).plusDays(1))
        .filter(day -> !remindedAt(day + "T11:00").isEmpty())
        .map(LocalDate::toString)
        .toList();
  }

  /** Whether the job looks at any on this day, in New South Wales and at the end of the morning. */
  public boolean isAnyFoundOn(String day) {
    return ask("""
    SELECT EXISTS (SELECT FROM transfers.find_requests_to_remind(ARRAY['NSW'],
      ARRAY['%1$s'::date], ARRAY[120], 120, '%1$s', ARRAY[]::uuid[], 10))\
    """
            .formatted(day))
        .equals("t");
  }

  /** Another server with the same work. */
  public Reminders another() {
    return new Reminders(transactions, plans, reminderEmails, lifecycle, links, gate, clock);
  }

  public JsonPath page(Sent which) {
    var staff = practices.person(which.practice(), "STAFF");
    var answer =
        postIn(
            practices.sessionOf(staff),
            path(which, "open"),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  /** What the list says about it. */
  public String listed(Sent which, String name) {
    var staff = practices.person(which.practice(), "STAFF");
    var answer =
        postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/requests/list".formatted(which.practice().id()),
            Map.of("list", "OPEN"));
    answer.then().statusCode(200);
    return answer
        .jsonPath()
        .getString("requests.find { it.id == '%s' }.%s".formatted(which.request(), name));
  }

  /** These parts of what the page says about reminders, with a line for each that is left out. */
  public String shown(Sent which, String... names) {
    var page = page(which);
    return Stream.of(names)
        .map(name -> page.getString("sent.reminders." + name))
        .map(value -> value == null ? "-" : value)
        .reduce((before, next) -> before + " " + next)
        .orElseThrow();
  }

  /** What the History says about days, reminders and the link. */
  public List<String> historyOf(Sent which) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE subject_id = '%s' AND (type LIKE '%%REMINDER%%' OR type LIKE '%%PAUSE%%'
          OR type IN ('ANSWER_TIME_OVER', 'LINK_EXTENDED'))
        ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(which.request()));
  }

  /** What an entry of the History says about a day before and after. */
  public static String days(String event, String before, String after) {
    return "%s {\"DEADLINE\": {\"NEW\": %s, \"OLD\": %s}}"
        .formatted(event, quoted(after), quoted(before));
  }

  private static String quoted(String day) {
    return day == null ? "null" : '"' + day + '"';
  }

  public static String made(int number) {
    return "REMINDER_MADE JOB {\"NUMBER\": %s}".formatted(number);
  }

  /** So many times its link was extended, and until when it works now, by the clock in Sydney. */
  public String linkOf(Sent which) {
    return ask(
        """
        SELECT times_extended || ' ' || to_char(real_end AT TIME ZONE 'Australia/Sydney',
          'YYYY-MM-DD HH24:MI')
        FROM (SELECT set_config('filesacross.practice', '%s', true) AS practice OFFSET 0) p
          CROSS JOIN LATERAL (SELECT g.* FROM core.access_grant g
            WHERE g.practice_id = p.practice::uuid AND g.id = '%s' OFFSET 0) g
          CROSS JOIN LATERAL core.end_with_stops(made_at, expires_at, '%s', basis) AS e (real_end)\
        """
            .formatted(which.practice().id(), which.link().link(), clock.instant()));
  }

  /** When the time of its link is over, with what was added for a suspension or a hold. */
  public Instant endOf(Sent which) {
    return Instant.parse(
        ask(
            """
            SELECT to_char(real_end AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
            FROM (SELECT set_config('filesacross.practice', '%s', true) AS practice OFFSET 0) p
              CROSS JOIN LATERAL (SELECT g.* FROM core.access_grant g
                WHERE g.practice_id = p.practice::uuid AND g.id = '%s' OFFSET 0) g
              CROSS JOIN LATERAL core.end_with_stops(made_at, expires_at, '%s', basis)
                AS e (real_end)\
            """
                .formatted(which.practice().id(), which.link().link(), clock.instant())));
  }

  /** And why it is closed. */
  public String statusOf(Sent which) {
    return ask(
        "SELECT concat_ws(' ', status, closed_reason) FROM transfers.request WHERE id = '%s'"
            .formatted(which.request()));
  }

  /** The day of a pause, its reason and the day that was chosen, as they are stored. */
  public String stored(Sent which) {
    return ask(
        """
        SELECT concat_ws(' ', coalesce(paused_until::text, '-'), coalesce(pause_reason, '-'),
          coalesce(remind_on::text, '-'))
        FROM transfers.request WHERE id = '%s'\
        """
            .formatted(which.request()));
  }

  /** The clean-up, which each practice has once an hour. */
  public void cleanUp() {
    helper.asAdministrator("UPDATE core.job SET due_at = '-infinity' WHERE type = 'CLEAN_UP'");
    cleanUp.runDue();
  }

  /** The only reminder that waits is being sent at this moment. */
  public void isBeingSent() {
    assertThat(
            helper.asAdministrator(
                """
                UPDATE core.email SET tries = 1, due_at = '%s' WHERE template = 'REQUEST_REMINDER'
                  AND state = 'WAITING' RETURNING 1\
                """
                    .formatted(clock.instant().plusSeconds(60))))
        .hasSize(1);
  }

  /** Somebody pressed "Send" again, and it hasn't left. Behind the back of the database. */
  public void isAboutToBeSentAgain(Sent which) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET sending_at = now(), sending_next = now(), sending_to = sent_to,
          sending_by = gen_random_uuid() WHERE id = '%s'\
        """
            .formatted(which.request()));
  }

  // What people do

  public static String path(Sent which, String what) {
    return "/api/staff/practices/%s/requests/%s/%s"
        .formatted(which.practice().id(), which.request(), what);
  }

  /** What Staff send. What is null is left out. */
  public Response pause(Sent which, String until, String reason, String shown, String extendTo) {
    return toPause(which, until, reason, shown, extendTo).get();
  }

  /** The same press for later, by somebody who is signed in already. */
  public Supplier<Response> toPause(
      Sent which, String until, String reason, String shown, String extendTo) {
    var staff = practices.person(which.practice(), "STAFF");
    var body = new HashMap<String, Object>();
    body.put("pressedBy", staff.email());
    body.put("until", until);
    body.put("reason", reason);
    body.put("shownUntil", shown);
    body.put("extendTo", extendTo);
    var session = practices.sessionOf(staff);
    return () -> postIn(session, path(which, "pause"), body);
  }

  /** The first pause, for which the link is long enough. */
  public void pause(Sent which, String until) {
    var answer = pause(which, until, null, null, null);
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(204);
  }

  /** Staff give its link more time, from a page with these. */
  public Response extend(Sent which, int moves, String until) {
    return toExtend(which, moves, until).get();
  }

  /** The same press for later, by somebody who is signed in already. */
  public Supplier<Response> toExtend(Sent which, int moves, String until) {
    var staff = practices.person(which.practice(), "STAFF");
    var session = practices.sessionOf(staff);
    return () ->
        postIn(
            session,
            path(which, "extend"),
            Map.of("pressedBy", staff.email(), "moves", moves, "until", until));
  }

  /** Staff end it from a page that is right about everything. */
  public void close(Sent which) {
    var page = page(which);
    var staff = practices.person(which.practice(), "STAFF");
    var body = new HashMap<String, Object>();
    body.put("pressedBy", staff.email());
    body.put("status", page.getString("status"));
    body.put("since", page.getString("since"));
    body.put("telling", page.getString("stop.telling"));
    body.put("choice", "NOT_REACHED");
    var answer = postIn(practices.sessionOf(staff), path(which, "close"), body);
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(204);
  }

  /** Staff open it again, from a page that is right about its end. */
  public Response reopen(Sent which) {
    return toReopen(which, "STAFF").get();
  }

  /** The same press for later, by somebody who is signed in already. */
  public Supplier<Response> toReopen(Sent which, String role) {
    var person = practices.person(which.practice(), role);
    var session = practices.sessionOf(person);
    var since = page(which).getString("since");
    return () ->
        postIn(session, path(which, "reopen"), Map.of("pressedBy", person.email(), "since", since));
  }

  /** It is ready to be sent, and was sent before. This one leaves with a new link. */
  public Sent sendReopened(Sent which) {
    press(which.practice(), which.request(), "send", addressOf(which)).then().statusCode(204);
    return new Sent(
        which.practice(),
        which.entry(),
        which.request(),
        addressOf(which),
        leaves(which.request(), which.link().asked().reference(), which.entry()));
  }

  private String addressOf(Sent which) {
    return ask(
        "SELECT address FROM transfers.directory_address WHERE entry_id = '%s'"
            .formatted(which.entry()));
  }

  public Response endPause(Sent which, String shown) {
    var staff = practices.person(which.practice(), "STAFF");
    return postIn(
        practices.sessionOf(staff),
        path(which, "pause/end"),
        Map.of("pressedBy", staff.email(), "shownUntil", shown));
  }

  /** In the browser that has the Request open. */
  public static Response choose(Sent which, String day) {
    var body = new HashMap<String, Object>();
    body.put("day", day);
    return which.link().post("/reminder", body);
  }

  public static JsonPath chosen(Sent which, String day) {
    var answer = choose(which, day);
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(200);
    return answer.jsonPath();
  }
}
