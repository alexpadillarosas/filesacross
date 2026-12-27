package com.filesacross.server.email;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailRefusedException;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailReports.Kind;
import com.filesacross.core.email.EmailReports.Report;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.SendingAddress;
import com.filesacross.core.gate.Gate;
import com.filesacross.server.testing.AuthenticatorApp;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Practice;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What happens to an email in the outbox when something goes wrong, tried with an invitation. */
@ServerTest
class EmailWorkerTest {

  private static final String GUEST = remember("sam.guest@clinic.example");

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject Outbox outbox;
  @Inject EmailSender recording;
  @Inject SendingAddress from;
  @Inject Gate gate;
  @Inject UploadLinks links;
  @Inject @Any Instance<ModuleEmails> modules;

  private final List<Report> reports = new ArrayList<>();
  private Practice practice;
  private AuthenticatorApp app;
  private String superAdmin;
  private String invitation;

  @BeforeEach
  void oneInvitationWaits() {
    helper.startEmpty();
    app = helper.account();
    superAdmin = helper.signedIn(app);
    practice = practices.add().one();
    invitation = invite(GUEST);
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private String invite(String email) {
    var answer =
        postIn(
            superAdmin,
            "/api/staff/practices/%s/invitations".formatted(practice.id()),
            Map.of("form", UUID.randomUUID(), "name", "Sam", "email", email));
    answer.then().statusCode(200);
    return answer.jsonPath().getString("id");
  }

  private EmailWorker workerWith(EmailSender sender) {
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

  /** What the list says about the last email. */
  private String stateOfGuest() {
    return ofGuest("emailState");
  }

  private String ofGuest(String what) {
    var people = getIn(superAdmin, "/api/staff/practices/%s/people".formatted(practice.id()));
    people.then().statusCode(200);
    return people.jsonPath().getString("people.find { it.id == '" + invitation + "' }." + what);
  }

  private List<String> rowOfGuest(String columns) {
    return helper.asAdministrator(
        "SELECT concat_ws(' ', %s) FROM core.email WHERE invitation_id = '%s'"
            .formatted(columns, invitation));
  }

  /** What a stopped server leaves behind: nothing after the claim is recorded. */
  private static class Stopped extends Error {
    private static final long serialVersionUID = 1L;
  }

  /** CRASH_BEFORE_SENT. */
  @Test
  void anEmailWhoseWorkerStoppedIsSentWhenTheClaimRunsOut() {
    var stopping =
        workerWith(_ -> {
          throw new Stopped();
        });
    assertThatThrownBy(stopping::sendDue).isInstanceOf(Stopped.class);

    var next = workerWith(recording);
    clock.forward(Duration.ofMinutes(2).minusSeconds(1));
    next.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    clock.forward(Duration.ofSeconds(1));
    next.sendDue();

    assertThat(SentEmails.all()).extracting(email -> email.to()).containsExactly(GUEST);
    helper.open(SentEmails.tokenIn(SentEmails.all().getFirst()));
    next.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
  }

  /** Also when it stops each time. The last try ends it, without a link. */
  @Test
  void aWorkerThatStopsAtEachTryIsGivenUpToo() {
    var stopping =
        workerWith(_ -> {
          throw new Stopped();
        });
    for (var number = 0; number < 6; number++) {
      assertThatThrownBy(stopping::sendDue).isInstanceOf(Stopped.class);
      clock.forward(Duration.ofMinutes(2));
    }
    stopping.sendDue();
    assertThat(stateOfGuest()).isEqualTo("FAILED");
  }

  /** SENDER_DOWN. */
  @Test
  void aSenderThatIsDownIsTriedAgainWithGrowingWaits() {
    var tries = new ArrayList<Duration>();
    var started = clock.instant();
    var worker =
        workerWith(_ -> {
          tries.add(Duration.between(started, clock.instant()));
          throw new TemporarilyUnavailableException("invented");
        });
    for (var minute = 0; minute < 12 * 60; minute++) {
      worker.sendDue();
      clock.forward(Duration.ofMinutes(1));
    }

    assertThat(tries)
        .containsExactly(
            Duration.ZERO,
            Duration.ofMinutes(1),
            Duration.ofMinutes(6),
            Duration.ofMinutes(36),
            Duration.ofMinutes(156),
            Duration.ofMinutes(516));
    superAdmin = helper.signedIn(app);
    assertThat(stateOfGuest()).isEqualTo("FAILED");
    assertThat(rowOfGuest("state, recipient, subject, body, closed_link"))
        .containsExactly("FAILED");

    sendAgain(GUEST);
    assertThat(stateOfGuest()).isEqualTo("NOT_SENT");
    workerWith(recording).sendDue();
    assertThat(SentEmails.all()).hasSize(1);
    assertThat(stateOfGuest()).isEqualTo("SENT");
  }

  private void sendAgain(String email) {
    var timesSent = Integer.valueOf(ofGuest("timesSent"));
    postIn(
            superAdmin,
            "/api/staff/invitations/%s/send-again".formatted(invitation),
            Map.of("email", email, "timesSent", timesSent))
        .then()
        .statusCode(200);
  }

  /** For exactly this email. The others go on, and it isn't tried again. */
  @Test
  void anEmailThatIsRefusedFailsAtOnce() {
    var other = remember("alex.guest@clinic.example");
    invite(other);
    var tries = new ArrayList<String>();
    var worker =
        workerWith(email -> {
          tries.add(email.to());
          if (email.to().equals(GUEST)) {
            throw new EmailRefusedException("invented");
          }
          return recording.send(email);
        });
    worker.sendDue();
    clock.forward(Duration.ofHours(1));
    worker.sendDue();
    assertThat(tries).containsExactly(GUEST, other);
    assertThat(stateOfGuest()).isEqualTo("FAILED");
    assertThat(ofGuest("state")).isEqualTo("WAITING");
  }

  /** The others would only find the same, and reports and the clean-up wait for the end. */
  @Test
  void aRunEndsWhenTheSenderIsDownAndTheRestStaysDue() {
    var others = List.of("one", "two");
    others.forEach(name -> invite(remember(name + ".guest@clinic.example")));
    var tries = new ArrayList<String>();
    workerWith(
            email -> {
              tries.add(email.to());
              throw new TemporarilyUnavailableException("invented");
            })
        .sendDue();

    assertThat(tries).containsExactly(GUEST);
    assertThat(stateOfGuest()).isEqualTo("TRYING_AGAIN");
    workerWith(recording).sendDue();
    assertThat(SentEmails.all()).hasSize(2);
    clock.forward(Duration.ofMinutes(1));
    workerWith(recording).sendDue();
    assertThat(SentEmails.all()).hasSize(3);
  }

  @Test
  void aRunEndsAfterAMinuteAndTheRestStaysDue() {
    for (var number = 0; number < 4; number++) {
      invite(remember("guest" + number + "@clinic.example"));
    }
    var slow =
        workerWith(email -> {
          clock.forward(Duration.ofSeconds(25));
          return recording.send(email);
        });
    slow.sendDue();
    assertThat(SentEmails.all()).hasSize(3);
    slow.sendDue();
    assertThat(SentEmails.all()).hasSize(5);
  }

  /** The server stops while many wait: the one under way is finished, and no other one begins. */
  @Test
  void stoppingLetsOnlyTheEmailUnderWayFinish() {
    for (var number = 0; number < 4; number++) {
      invite(remember("guest" + number + "@clinic.example"));
    }
    var worker = new AtomicReference<EmailWorker>();
    worker.set(
        workerWith(email -> {
          worker.get().stop();
          return recording.send(email);
        }));
    worker.get().sendDue();
    worker.get().sendDue();

    assertThat(SentEmails.all()).hasSize(1);
    assertThat(stateOfGuest()).isEqualTo("SENT");
    assertThat(
            helper.asAdministrator("SELECT DISTINCT tries FROM core.email WHERE state <> 'SENT'"))
        .containsExactly("0");
  }

  /** Whether an email can't be taken or its result can't be stored: only this one waits. */
  @ParameterizedTest
  @CsvSource({"tries, 2", "message_id, 3"})
  void theDatabaseFailsForOneEmail(String column, int sent) {
    for (var name : List.of("one", "two")) {
      invite(remember(name + ".guest@clinic.example"));
    }
    helper.asAdministrator(
        """
        CREATE FUNCTION public.fail() RETURNS trigger LANGUAGE plpgsql AS
          $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER fail BEFORE UPDATE OF %1$s ON core.email FOR EACH ROW
          WHEN (OLD.invitation_id = '%2$s' AND NEW.%1$s IS DISTINCT FROM OLD.%1$s)
          EXECUTE FUNCTION public.fail()\
        """
            .formatted(column, invitation));
    var worker = workerWith(recording);
    try {
      worker.sendDue();
    } finally {
      helper.asAdministrator("DROP FUNCTION public.fail CASCADE");
    }
    assertThat(SentEmails.all()).hasSize(sent);
    assertThat(rowOfGuest("state")).containsExactly("WAITING");
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.email WHERE state = 'WAITING'"))
        .containsExactly("1");

    clock.forward(Duration.ofMinutes(2));
    worker.sendDue();
    assertThat(SentEmails.all()).hasSize(sent + 1);
    assertThat(stateOfGuest()).isEqualTo("SENT");
  }

  @Test
  void anEmailWhoseLinkIsTooOldIsNotSent() {
    clock.forward(Duration.ofDays(7));
    workerWith(recording).sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(rowOfGuest("id")).isEmpty();
    superAdmin = helper.signedIn(app);
    assertThat(ofGuest("state")).isEqualTo("EXPIRED");
    assertThat(stateOfGuest()).isNull();
  }

  /** One that fails, whatever the reason, doesn't stop the others. */
  @Test
  void theOthersDoNotWaitForOneThatFails() {
    var other = remember("alex.guest@clinic.example");
    invite(other);
    workerWith(
            email -> {
              if (email.to().equals(GUEST)) {
                throw new IllegalArgumentException("invented");
              }
              return recording.send(email);
            })
        .sendDue();
    assertThat(SentEmails.all()).extracting(email -> email.to()).containsExactly(other);
  }

  /** TWO_WORKERS: the second one comes while the first one is sending. */
  @Test
  void whileOneWorkerSendsAnotherOneDoesNot() {
    var second = workerWith(recording);
    workerWith(
            email -> {
              second.sendDue();
              assertThat(SentEmails.all()).isEmpty();
              return recording.send(email);
            })
        .sendDue();
    second.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
  }

  /** TWO_WORKERS, all at once. */
  @Test
  void manyWorkersSendEachEmailOnce() throws Exception {
    for (var number = 0; number < 8; number++) {
      invite(remember("guest" + number + "@clinic.example"));
    }
    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      Callable<Void> work =
          () -> {
            workerWith(recording).sendDue();
            return null;
          };
      for (var done : threads.invokeAll(List.of(work, work, work, work))) {
        done.get();
      }
    }
    assertThat(SentEmails.all()).hasSize(9);
    assertThat(SentEmails.all()).extracting(email -> email.to()).doesNotHaveDuplicates();
  }

  /** An email that was replaced while it was being sent changes nothing about the new one. */
  @Test
  void theNewEmailIsSentAfterTheOldOneThatWasUnderWay() {
    var worker = workerWith(recording);
    var first = new EmailWorker[1];
    first[0] =
        workerWith(email -> {
          sendAgain(GUEST);
          // Otherwise it would go on with the new one.
          first[0].stop();
          return recording.send(email);
        });
    first[0].sendDue();
    assertThat(rowOfGuest("state, tries")).containsExactly("WAITING 0");
    worker.sendDue();
    assertThat(SentEmails.all()).hasSize(2);
    assertThat(rowOfGuest("state")).containsExactly("SENT");
  }

  /** BOUNCED, also twice and out of order. The strongest report counts. */
  @ParameterizedTest
  @CsvSource({
    "RETURNED, RETURNED",
    "NO_MAILBOX, NO_MAILBOX",
    "DELAYED, DELAYED",
    "DELIVERED, DELIVERED",
    "DELAYED DELIVERED, DELIVERED",
    "DELIVERED DELAYED, DELIVERED",
    "DELAYED DELAYED, DELAYED",
    "RETURNED RETURNED, RETURNED",
    "RETURNED DELAYED, RETURNED",
    "RETURNED DELIVERED, RETURNED",
    "DELIVERED RETURNED, RETURNED",
    "DELIVERED COMPLAINT, COMPLAINT",
    "COMPLAINT DELIVERED, COMPLAINT"
  })
  void whatTheProviderReportsIsShown(String kinds, String expected) {
    var worker = workerWith(recording);
    worker.sendDue();
    var messageId = rowOfGuest("message_id").getFirst();
    for (var kind : kinds.split(" ")) {
      reports.add(new Report(messageId, Kind.valueOf(kind), UUID.randomUUID().toString()));
      worker.readReports();
      assertThat(reports).isEmpty();
    }
    assertThat(stateOfGuest()).isEqualTo(expected);
  }

  @Test
  void theAddressOfAReturnedEmailCanBeCorrected() {
    var worker = workerWith(recording);
    worker.sendDue();
    var messageId = rowOfGuest("message_id").getFirst();
    reports.add(new Report(messageId, Kind.RETURNED, "1"));
    worker.readReports();

    var corrected = remember("sam.corrected@clinic.example");
    sendAgain(corrected);
    // A late report about the email before.
    reports.add(new Report(messageId, Kind.RETURNED, "2"));
    worker.readReports();

    assertThat(reports).isEmpty();
    assertThat(ofGuest("email")).isEqualTo(corrected);
    assertThat(ofGuest("state")).isEqualTo("WAITING");
    assertThat(stateOfGuest()).isEqualTo("NOT_SENT");
    worker.sendDue();
    assertThat(SentEmails.all())
        .extracting(email -> email.to())
        .containsExactlyInAnyOrder(GUEST, corrected);
    assertThat(stateOfGuest()).isEqualTo("SENT");
  }

  @Test
  void aReportAboutAnUnknownEmailChangesNothing() {
    var before = helper.asAdministrator("SELECT e::text FROM core.email e ORDER BY 1");
    reports.add(new Report("invented", Kind.RETURNED, "1"));
    workerWith(recording).readReports();
    assertThat(reports).isEmpty();
    assertThat(helper.asAdministrator("SELECT e::text FROM core.email e ORDER BY 1"))
        .isEqualTo(before);
  }
}
