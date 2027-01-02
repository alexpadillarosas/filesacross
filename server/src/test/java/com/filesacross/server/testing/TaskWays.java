package com.filesacross.server.testing;

import static com.filesacross.server.testing.EmailedForm.give;
import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.SendingAddress;
import com.filesacross.core.files.Compared;
import com.filesacross.core.files.FileCheck.Answer;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.server.testing.RemindedRequests.Sent;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.PatientCalls;
import com.filesacross.transfers.requests.PatientMessage;
import com.filesacross.transfers.requests.ReleaseWork;
import com.filesacross.transfers.requests.TaskReason;
import io.restassured.response.Response;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * How each reason of {@link TaskReason} comes, and how it goes by itself, by what people and jobs
 * really do. A new reason doesn't compile without both.
 */
@ApplicationScoped
public class TaskWays {

  private static final String LISTING = "https://listing.example/called";

  /**
   * A moment in which something waits.
   *
   * @param practice whose Staff see it
   * @param task the ID of its row
   * @param request the one that it is about, or null for an address
   * @param solve what ends it
   */
  public record Waiting(Practice practice, String task, String request, Runnable solve) {

    public void isSolved() {
      solve.run();
    }
  }

  private final SignInHelper helper;
  private final TestClock clock;
  private final TwoPractices practices;
  private final RemindedRequests all;
  private final OpenedRequests requests;
  private final EmailedForm emailed;
  private final TestSender sender;
  private final TestRecords records;
  private final ReleaseWork releases;
  private final CleanUp cleanUp;
  private final EmailWorker emails;
  private final PatientCalls patientCalls;
  private final Transactions transactions;
  private final Outbox outbox;
  private final EmailSender sending;
  private final SendingAddress from;
  private final UploadLinks links;
  private final Instance<ModuleEmails> modules;
  private final Gate gate;

  TaskWays(
      SignInHelper helper,
      Clock clock,
      TwoPractices practices,
      RemindedRequests all,
      OpenedRequests requests,
      EmailedForm emailed,
      TestSender sender,
      TestRecords records,
      ReleaseWork releases,
      CleanUp cleanUp,
      EmailWorker emails,
      PatientCalls patientCalls,
      Transactions transactions,
      Outbox outbox,
      EmailSender sending,
      SendingAddress from,
      UploadLinks links,
      @Any Instance<ModuleEmails> modules,
      Gate gate) {
    this.helper = helper;
    this.clock = (TestClock) clock;
    this.practices = practices;
    this.all = all;
    this.requests = requests;
    this.emailed = emailed;
    this.sender = sender;
    this.records = records;
    this.releases = releases;
    this.cleanUp = cleanUp;
    this.emails = emails;
    this.patientCalls = patientCalls;
    this.transactions = transactions;
    this.outbox = outbox;
    this.sending = sending;
    this.from = from;
    this.links = links;
    this.modules = modules;
    this.gate = gate;
  }

  /** Two practices, in which nothing waits for anybody. */
  public void begin() {
    sender.clear();
    records.clear();
    all.begin();
    nothingWaits();
  }

  /** Nobody called or proposed anything, and nothing of the usual practices is open. */
  private void nothingWaits() {
    helper.asAdministrator("TRUNCATE transfers.directory_call, transfers.patient_call");
    helper.asAdministrator("DELETE FROM transfers.address_change");
  }

  /** Everything is new, and then this is the only reason why something waits. */
  public Waiting begin(TaskReason reason) {
    return switch (reason) {
      case FORM_RETURNED, FORM_ADDRESS, FORM_LOCKED, FORM_UNSIGNED, FORM_OVER -> {
        emailed.prepare();
        nothingWaits();
        yield ofForm(reason);
      }
      default -> {
        begin();
        yield of(reason);
      }
    };
  }

  /** The same in practices that {@link #begin} made. Not for a form. */
  private Waiting of(TaskReason reason) {
    return switch (reason) {
      case REFUSED -> {
        var which = all.opened();
        answer(which, "CANNOT_SEND");
        yield waiting(which, () -> all.sendAgain(which));
      }
      case CANNOT_UPLOAD -> {
        var which = all.opened();
        answer(which, "NEEDS_HELP");
        yield waiting(which, () -> ok(resume(which)));
      }
      case LOCKED -> {
        var which = all.sent();
        lock(which);
        yield waiting(which, () -> unlock(which));
      }
      case CHANGE_PROPOSED -> {
        var which = all.sent();
        var other = practices.person(all.two(), "STAFF");
        var change =
            propose(all.two(), other, which.entry(), which.address(), "new@middle.example");
        yield waiting(
            which,
            () ->
                post(
                    all.two(),
                    other,
                    "directory/changes/%s/take-back".formatted(change),
                    Map.of("pressedBy", other.email())));
      }
      case ADDRESS_REPLACED -> {
        var which = all.sent();
        var next = remember("new@middle.example");
        // Two people and the Super Admin decide that, and another test has it.
        practices.replaceAddress(all.two(), which.entry(), next);
        clock.forward(Duration.ofSeconds(1));
        yield waiting(which, () -> all.sendAgain(sentTo(which, next)));
      }
      case CONFIRMED_AGAIN -> {
        var which = all.sent();
        report(which, EmailReports.Kind.RETURNED);
        confirm(all.two(), which.entry(), which.address());
        yield waiting(which, () -> all.sendAgain(which));
      }
      case EMAIL_RETURNED -> {
        var which = all.sent();
        report(which, EmailReports.Kind.RETURNED);
        yield waiting(
            which,
            () -> {
              confirm(all.two(), which.entry(), which.address());
              all.sendAgain(which);
            });
      }
      case RAN_OUT -> {
        var which = all.opened();
        ranOut(which);
        yield waiting(which, () -> all.pause(which, inDays(3)));
      }
      case NOT_OPENED -> {
        var which = all.sent();
        // It left on Thursday, so Friday, Monday and Tuesday are over.
        clock.stopAt(RemindedRequests.moment("2026-12-30T00:00"));
        yield waiting(which, () -> all.openAgain(which));
      }
      case RECORD_BLOCKED -> {
        var which = all.opened();
        receive(which, "record.pdf");
        block(which, 1);
        // Nobody can confirm them, so without this only their time ends it, which is another
        // reason.
        yield waiting(which, () -> askForMore(which));
      }
      case NOT_COLLECTED -> {
        var which = all.opened();
        receive(which, "record.pdf");
        letFilesEnd(which);
        yield waiting(which, () -> askForMore(which));
      }
      case TELL_PATIENT -> {
        var which = all.opened();
        tell(which, PatientMessage.SENT);
        yield new Waiting(
            which.practice(),
            "patient-" + which.request(),
            which.request(),
            () -> ok(told(which, openCalls(which))));
      }
      case TO_SEND -> {
        var which = all.sent();
        all.close(which);
        ok(all.reopen(which));
        yield waiting(which, () -> all.sendReopened(which));
      }
      case FILE_OF_ANOTHER -> ofFile(RefusedWhy.OTHER_PERSON);
      case FILE_OF_SEVERAL -> ofFile(RefusedWhy.SEVERAL_PEOPLE);
      case ROUND_WAITS -> {
        var which = all.opened();
        var files = receive(which, "record.pdf");
        // Nobody knows its address, until somebody calls it again.
        report(which, EmailReports.Kind.RETURNED);
        blockAsWrong(which, files, files);
        yield waiting(
            which,
            () -> {
              confirm(all.two(), which.entry(), which.address());
              askForRightFiles(which);
            });
      }
      case RECORD_ARRIVED -> {
        var which = all.opened();
        var files = receive(which, "record.pdf");
        yield waiting(which, () -> confirmFiles(which, files));
      }
      case FILE_BLOCKED -> {
        var which = all.opened();
        var files = receive(which, "record.pdf", "letter.pdf");
        block(which, 1);
        yield waiting(which, () -> confirmFiles(which, files));
      }
      case LINK_ENDS -> {
        var which = all.opened();
        clock.stopAt(RemindedRequests.moment("2027-02-16T12:00"));
        yield waiting(which, () -> ok(all.extend(which, 0, "2027-03-24")));
      }
      case SECOND_CALL -> {
        var entry = all.entry("NSW");
        var admin = practices.person(all.one(), "PRACTICE_ADMIN");
        addedBy(all.one(), admin, entry);
        var call = call(all.one(), admin, entry, "desk@second.example");
        yield new Waiting(all.one(), "call-" + call, null, () -> decideCall(all.one(), call));
      }
      case DECIDE_CHANGE -> {
        var entry = all.entry("NSW");
        practices.confirmAddress(all.two(), entry, "desk@second.example");
        var admin = practices.person(all.one(), "PRACTICE_ADMIN");
        var change =
            propose(all.one(), admin, entry, "desk@second.example", "other@second.example");
        yield new Waiting(
            all.one(), "change-" + change, null, () -> decideChange(all.one(), change));
      }
      case FORM_RETURNED, FORM_ADDRESS, FORM_LOCKED, FORM_UNSIGNED, FORM_OVER -> ofForm(reason);
    };
  }

  /** It is for two Old Practices, and its row stands for both. */
  private Waiting ofForm(TaskReason reason) {
    if (reason == TaskReason.FORM_OVER) {
      helper.asAdministrator("INSERT INTO core.setting VALUES ('form.emailed', 5)");
    }
    var token = emailed.link();
    Runnable solve = emailed::link;
    switch (reason) {
      case FORM_RETURNED -> {
        ok(emailed.open(token).call("return", Map.of("version", 1, "problem", "NAME")));
        solve = () -> ok(emailed.change("name", remember("Zoë Invented-Corrected")));
      }
      case FORM_ADDRESS -> {
        report(
            emailed.one("SELECT message_id FROM core.email WHERE template = 'FORM_TO_SIGN'"),
            EmailReports.Kind.RETURNED);
        solve = () -> ok(emailed.send(remember("right.athome@patient.example")));
      }
      case FORM_LOCKED -> {
        for (var time = 0; time < 5; time++) {
          give(null, token, EmailedForm.WRONG);
        }
      }
      case FORM_UNSIGNED -> {
        clock.forward(Duration.ofDays(12));
        emailed.signInAgain();
        solve = () -> ok(emailed.open(token).sign());
      }
      case FORM_OVER -> {
        // Its link ends before the time to sign does.
        clock.forward(Duration.ofDays(5));
        emailed.signInAgain();
      }
      default -> throw new AssertionError(reason);
    }
    var oldest =
        emailed.one(
            "SELECT id FROM transfers.request WHERE pack_id = '%s' ORDER BY created_at, id::text"
                .formatted(emailed.pack()));
    return new Waiting(emailed.both().one(), "request-" + oldest, oldest, solve);
  }

  private Waiting ofFile(RefusedWhy why) {
    var which = all.opened();
    // Nobody can leave out the only file.
    sender.check(sender.upload(which.link(), "record.pdf"), Compared.MATCHED);
    sender.check(sender.upload(which.link(), "other.pdf"), new Answer.Refused(why, null));
    var file = TestSender.files(which.link()).getString("refused[0].id");
    return waiting(which, () -> ok(TestSender.leaveOut(which.link(), file)));
  }

  private static Waiting waiting(Sent which, Runnable solve) {
    return new Waiting(which.practice(), "request-" + which.request(), which.request(), solve);
  }

  // What people do

  private static void ok(Response answer) {
    assertThat(answer.statusCode()).as(answer.asString()).isIn(200, 204);
  }

  private Response post(Practice practice, Person who, String what, Object body) {
    var answer =
        postIn(
            practices.sessionOf(who),
            "/api/staff/practices/%s/%s".formatted(practice.id(), what),
            body);
    ok(answer);
    return answer;
  }

  /** The same Request, whose Old Practice has another address by now. */
  public Sent sentTo(Sent which, String address) {
    return new Sent(which.practice(), which.entry(), which.request(), address, which.link());
  }

  public void answer(Sent which, String kind) {
    clock.forward(Duration.ofSeconds(1));
    ok(which.link().post("/answer", Map.of("kind", kind, "press", UUID.randomUUID())));
    clock.forward(Duration.ofSeconds(1));
  }

  public Response resume(Sent which) {
    var staff = practices.person(which.practice(), "STAFF");
    return postIn(
        practices.sessionOf(staff),
        RemindedRequests.path(which, "resume"),
        Map.of(
            "pressedBy",
            staff.email(),
            "answer",
            all.ask(
                "SELECT id FROM transfers.request_answer WHERE request_id = '%s' ORDER BY id DESC"
                    .formatted(which.request()))));
  }

  /** Twenty wrong codes, each from another visitor. One must have been asked for. */
  public void lock(Sent which) {
    // Only what was typed after the link was made counts.
    clock.forward(Duration.ofSeconds(1));
    which
        .link()
        .post("/code", Map.of("token", which.link().token(), "codesSent", codesSent(which)))
        .then()
        .statusCode(200);
    var body =
        Map.<String, Object>of("token", which.link().token(), "code", "000000", "remember", false);
    var said = new ArrayList<String>();
    for (var time = 0; time < 20; time++) {
      // Five from one network would only block that network.
      var network = helper.otherAddress();
      // The first answer only gives it the cookie that tells it from others.
      var cookies = enter(which, network, Map.of(), body).getCookies();
      var answer = enter(which, network, cookies, body);
      assertThat(answer.statusCode()).as("%s: %s", time, answer.asString()).isIn(409, 422, 429);
      said.add(answer.asString());
    }
    assertThat(all.page(which).getString("sent.lockedAt")).as("%s", said).isNotNull();
  }

  private static Response enter(
      Sent which, String network, Map<String, String> cookies, Map<String, Object> body) {
    return Sites.on(VISITOR_HOST)
        .header("Origin", VISITOR_ORIGIN)
        .header("X-Forwarded-For", network)
        .cookies(cookies)
        .contentType("application/json")
        .body(body)
        .post("/api/visitor/links/" + which.link().link() + "/enter");
  }

  private int codesSent(Sent which) {
    return Integer.parseInt(
        all.ask(
            "SELECT codes_sent FROM core.access_grant WHERE id = '%s'"
                .formatted(which.link().link())));
  }

  public void unlock(Sent which) {
    var lockedAt = all.page(which).getString("sent.lockedAt");
    var staff = practices.person(which.practice(), "STAFF");
    post(
        which.practice(),
        staff,
        "requests/%s/unlock".formatted(which.request()),
        Map.of("pressedBy", staff.email(), "lockedAt", lockedAt));
  }

  private static Map<String, Object> form(Person who, String email) {
    return new HashMap<>(
        Map.of(
            "form",
            UUID.randomUUID(),
            "typedBy",
            who.email(),
            "details",
            Map.of("called", true, "listing", LISTING, "email", remember(email))));
  }

  /** Gives the ID of the change. */
  public String propose(Practice by, Person who, UUID entry, String shown, String email) {
    var form = form(who, email);
    form.put("oldEmail", shown);
    return post(by, who, "directory/entries/%s/changes".formatted(entry), form)
        .jsonPath()
        .getString("change.id");
  }

  public void decideChange(Practice practice, String change) {
    var staff = practices.person(practice, "STAFF");
    post(
        practice,
        staff,
        "directory/changes/%s/decide".formatted(change),
        Map.of("approved", true, "pressedBy", staff.email()));
  }

  /** Gives the ID of the call. */
  public String call(Practice by, Person who, UUID entry, String email) {
    return post(by, who, "directory/entries/%s/calls".formatted(entry), form(who, email))
        .jsonPath()
        .getString("call.id");
  }

  public void decideCall(Practice practice, String call) {
    var staff = practices.person(practice, "STAFF");
    post(
        practice,
        staff,
        "directory/calls/%s/decide".formatted(call),
        Map.of("listed", true, "pressedBy", staff.email()));
  }

  public void confirm(Practice by, UUID entry, String email) {
    clock.forward(Duration.ofMinutes(1));
    call(by, practices.person(by, "STAFF"), entry, email);
    clock.forward(Duration.ofSeconds(1));
  }

  /** Whoever added an entry can't confirm its address alone. */
  public void addedBy(Practice practice, Person person, UUID entry) {
    helper.asAdministrator(
        """
        INSERT INTO transfers.directory_addition (entry_id, form_id, added_by, added_at, practice_id)
        VALUES ('%s', gen_random_uuid(), '%s', '%s', '%s')\
        """
            .formatted(entry, person.id(), clock.instant(), practice.id()));
  }

  /** The provider says something about the email that brought the link. */
  public void report(Sent which, EmailReports.Kind kind) {
    report(
        all.ask(
            "SELECT message_id FROM core.email WHERE grant_id = '%s' AND template = 'REQUEST'"
                .formatted(which.link().link())),
        kind);
  }

  /** The same about any email, by the ID that the provider gave it. */
  public void report(String message, EmailReports.Kind kind) {
    var reports = new ArrayList<EmailReports.Report>();
    reports.add(new EmailReports.Report(message, kind, "receipt"));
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
    new EmailWorker(transactions, outbox, sending, given, from, links, modules, gate, clock)
        .readReports();
    assertThat(reports).isEmpty();
  }

  /** Every reminder left, and nobody answered. */
  public void ranOut(Sent which) {
    var day = LocalDate.parse("2026-12-28");
    for (var days = 0; days < 60 && ranOutAt(which).equals("-"); days++) {
      all.remindedAt(day.plusDays(days) + "T11:00");
    }
    assertThat(ranOutAt(which)).isNotEqualTo("-");
    clock.forward(Duration.ofSeconds(1));
  }

  private String ranOutAt(Sent which) {
    return all.ask(
        "SELECT coalesce(reminders_ran_out_at::text, '-') FROM transfers.request WHERE id = '%s'"
            .formatted(which.request()));
  }

  /** What was asked for arrives, and it is about the right person. */
  public List<String> receive(Sent which, String... names) {
    var files = Stream.of(names).map(name -> sender.upload(which.link(), name)).toList();
    ok(TestSender.send(which.link(), files.toArray(String[]::new)));
    files.forEach(file -> sender.check(file, Compared.MATCHED));
    releases.runDue();
    assertThat(all.statusOf(which)).isEqualTo("RECEIVED");
    return files;
  }

  /** Something is missing, so the Old Practice gets a new link at once, whose email waits alone. */
  public void askForMore(Sent which) {
    emails.sendDue();
    var page = all.page(which);
    var staff = practices.person(which.practice(), "STAFF");
    var body = new HashMap<String, Object>();
    body.put("pressedBy", staff.email());
    body.put("press", UUID.randomUUID());
    body.put("status", page.getString("status"));
    body.put("address", page.getString("moreFiles.address"));
    body.put("newest", page.getString("moreFiles.newest"));
    body.put("message", remember("Invented: what is missing"));
    post(which.practice(), staff, "requests/%s/more-files".formatted(which.request()), body);
    assertThat(all.statusOf(which)).isEqualTo("SENT");
  }

  /** The same Request with the link that its Old Practice got for more files. */
  public Sent openedForMore(Sent which) {
    var link = requests.openNewest(which.link());
    return new Sent(which.practice(), which.entry(), which.request(), which.address(), link);
  }

  /** Somebody downloads each one that isn't blocked, and then says that they are the right ones. */
  public void confirmFiles(Sent which, List<String> files) {
    var staff = practices.person(which.practice(), "STAFF");
    var blocked =
        helper.asAdministrator(
            "SELECT id FROM core.incoming_file WHERE virus_found_at IS NOT NULL AND id::text = ANY ('{%s}')"
                .formatted(String.join(",", files)));
    for (var file : files) {
      if (!blocked.contains(file)) {
        post(
            which.practice(),
            staff,
            "requests/%s/files/%s/download".formatted(which.request(), file),
            Map.of("openedBy", staff.email()));
      }
    }
    var newest =
        all.ask(
            "SELECT subject_id FROM core.incoming_file WHERE id = '%s'"
                .formatted(files.getFirst()));
    post(
        which.practice(),
        staff,
        "requests/%s/right-patient".formatted(which.request()),
        Map.of(
            "pressedBy",
            staff.email(),
            "newest",
            newest,
            "files",
            files,
            "blocked",
            blocked,
            "confirmed",
            true));
    assertThat(all.statusOf(which)).isEqualTo("COMPLETE");
  }

  /** The practice is warned, nobody confirms anything, and then the files are deleted. */
  public void letFilesEnd(Sent which) {
    for (var days = 0; days < 40 && !all.statusOf(which).equals("NOT_COLLECTED"); days++) {
      clock.forward(Duration.ofDays(1));
      helper.asAdministrator("UPDATE core.job SET due_at = '-infinity' WHERE type = 'CLEAN_UP'");
      cleanUp.runDue();
      emails.sendDue();
    }
    assertThat(all.statusOf(which)).isEqualTo("NOT_COLLECTED");
  }

  /** A virus is found in so many of its files that had none. */
  public void block(Sent which, int count) {
    helper.asAdministrator(
        """
        UPDATE core.incoming_file SET virus_found_at = '%s' WHERE id IN (
          SELECT f.id FROM core.incoming_file f JOIN transfers.delivery d ON d.id = f.subject_id
          WHERE d.request_id = '%s' AND f.virus_found_at IS NULL ORDER BY f.number LIMIT %s)\
        """
            .formatted(clock.instant(), which.request(), count));
  }

  /** Somebody must phone, although an email could tell it. */
  public void tell(Sent which, PatientMessage about) {
    transactions.run(
        PracticeScope.of(which.practice().id()),
        connection -> {
          patientCalls.add(connection, UUID.fromString(which.request()), about);
          return null;
        });
  }

  public List<String> openCalls(Sent which) {
    return helper.asAdministrator(
        """
        SELECT id FROM transfers.patient_call WHERE request_id = '%s' AND told_at IS NULL
        ORDER BY made_at, id\
        """
            .formatted(which.request()));
  }

  public Response told(Sent which, List<String> calls) {
    return told(which, practices.person(which.practice(), "STAFF"), calls);
  }

  public Response told(Sent which, Person who, List<String> calls) {
    return postIn(
        practices.sessionOf(who),
        RemindedRequests.path(which, "told"),
        Map.of("pressedBy", who.email(), "calls", calls));
  }

  /**
   * Somebody says that some of its files aren't the Patient's.
   *
   * @param files all that the practice has
   */
  public Response blockAsWrong(Sent which, List<String> files, List<String> wrong) {
    emails.sendDue();
    var page = all.page(which);
    var staff = practices.person(which.practice(), "STAFF");
    var body = new HashMap<String, Object>();
    body.put("pressedBy", staff.email());
    body.put("press", UUID.randomUUID());
    body.put("newest", page.getString("rounds[0].id"));
    body.put(
        "answers",
        files.stream()
            .map(file ->
                Map.of("file", file, "answer", wrong.contains(file) ? "SOMEONE_ELSE" : "THEIRS"))
            .toList());
    var address = page.getString("moreFiles.address");
    if (address != null) {
      body.put("address", address);
    }
    return post(
        which.practice(), staff, "requests/%s/wrong-patient".formatted(which.request()), body);
  }

  /** Something was in the way when files were blocked, and isn't any more. */
  public void askForRightFiles(Sent which) {
    var staff = practices.person(which.practice(), "STAFF");
    post(
        which.practice(),
        staff,
        "requests/%s/wrong-patient/ask".formatted(which.request()),
        Map.of(
            "pressedBy", staff.email(), "address", all.page(which).getString("moreFiles.address")));
    assertThat(all.statusOf(which)).isEqualTo("SENT");
  }

  /** In Sydney. */
  public String inDays(int days) {
    return LocalDate.ofInstant(clock.instant(), RemindedRequests.SYDNEY).plusDays(days).toString();
  }
}
