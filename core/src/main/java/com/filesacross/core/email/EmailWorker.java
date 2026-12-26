package com.filesacross.core.email;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.InboxRows;
import com.filesacross.core.email.EmailReports.Report;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.Outbox.ClosedSecret;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.PracticeState;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.signin.SuperAdminAccount;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * Sends what waits in the {@link Outbox} (AD-9, AD-10). It takes an email for a short time in one
 * transaction, sends it outside any, and records the result in another. When it stops in between,
 * that time runs out and the email is sent again, so somebody can rarely get it twice.
 */
@ApplicationScoped
public class EmailWorker {

  private static final Logger LOG = Logger.getLogger(EmailWorker.class);

  /** Longer than encryption and sending can take together. */
  static final Duration CLAIM = Duration.ofMinutes(2);

  /** So that reports and the clean-up, which use the same thread, never wait long. */
  static final Duration LONGEST_RUN = Duration.ofMinutes(1);

  /** After each failed try. The try after the last one is the last. */
  static final List<Duration> WAITS =
      List.of(
          Duration.ofMinutes(1),
          Duration.ofMinutes(5),
          Duration.ofMinutes(30),
          Duration.ofHours(2),
          Duration.ofHours(6));

  private static final int MOST_TRIES = WAITS.size() + 1;

  /**
   * @param recipient null when it is for the Super Admin or the Reply Inbox and there is none
   * @param secret null when the email holds none
   * @param number of this try, which begins with 1
   */
  private record Claimed(
      UUID id,
      PracticeScope scope,
      PracticeState practice,
      Template template,
      String recipient,
      String subject,
      String body,
      ClosedSecret secret,
      int number) {}

  private final Transactions transactions;
  private final Outbox outbox;
  private final EmailSender sender;
  private final EmailReports reports;
  private final SendingAddress from;
  private final Gate gate;
  private final Clock clock;
  private volatile boolean stopping;

  public EmailWorker(
      Transactions transactions,
      Outbox outbox,
      EmailSender sender,
      EmailReports reports,
      SendingAddress from,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.outbox = outbox;
    this.sender = sender;
    this.reports = reports;
    this.from = from;
    this.gate = gate;
    this.clock = clock;
  }

  /** The email under way is finished, and no other one begins. */
  public void stop() {
    stopping = true;
  }

  /**
   * Tries what is due, each one on its own. It ends early when the server stops, when it takes
   * long, or when a service doesn't work, which the others would only find out again. The rest
   * stays due.
   */
  public void sendDue() {
    var end = clock.instant().plus(LONGEST_RUN);
    var due =
        transactions.run(
            PracticeScope.NONE, connection -> Lookups.dueEmails(connection, clock.instant()));
    for (var one : due) {
      if (stopping || !clock.instant().isBefore(end)) {
        return;
      }
      try {
        var claimed = claim(one);
        if (claimed.isPresent() && !send(claimed.get())) {
          return;
        }
      } catch (RuntimeException e) {
        // The others don't wait for it. It comes again when its claim runs out.
        LOG.errorf("Email %s: the database failed: %s", one.id(), ErrorSummary.of(e));
      }
    }
  }

  private Optional<Claimed> claim(Lookups.Due due) {
    var claimed = transactions.run(due.scope(), connection -> claim(connection, due));
    return claimed.map(
        email -> email.template().audience() == Audience.SUPER_ADMIN ? toSuperAdmin(email) : email);
  }

  /** In a transaction of its own, because no practice can see the Super Admin. */
  private Claimed toSuperAdmin(Claimed email) {
    var address =
        transactions.run(PracticeScope.PLATFORM, SuperAdminAccount::emailAddress).orElse(null);
    return new Claimed(
        email.id(),
        email.scope(),
        email.practice(),
        email.template(),
        address,
        email.subject(),
        email.body(),
        email.secret(),
        email.number());
  }

  /** Nothing when another worker has it, when it isn't valid any more, or after the last try. */
  private Optional<Claimed> claim(Connection connection, Lookups.Due due) throws SQLException {
    var now = clock.instant();
    try (var question =
        connection.prepareStatement(
            """
            SELECT template, recipient, subject, body, closed_link, valid_until, tries
            FROM core.email WHERE id = ? AND state = 'WAITING' AND due_at <= ?
            FOR UPDATE SKIP LOCKED\
            """)) {
      question.setObject(1, due.id());
      question.setObject(2, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return Optional.empty();
        }
        if (!now.isBefore(answer.getObject(6, OffsetDateTime.class).toInstant())) {
          delete(connection, due.id());
          return Optional.empty();
        }
        var tries = answer.getInt(7);
        if (tries >= MOST_TRIES) {
          // The worker stopped during the last try.
          fail(connection, due.id(), tries);
          return Optional.empty();
        }
        take(connection, due.id(), tries, now.plus(CLAIM));
        var closed = answer.getBytes(5);
        var template = Template.valueOf(answer.getString(1));
        return Optional.of(
            new Claimed(
                due.id(),
                due.scope(),
                PracticeStates.current(connection),
                template,
                template.audience() == Audience.REPLY_INBOX
                    ? InboxRows.addressInUse(connection).orElse(null)
                    : answer.getString(2),
                answer.getString(3),
                answer.getString(4),
                closed == null ? null : new ClosedSecret(due.id(), closed),
                tries + 1));
      }
    }
  }

  /** False when a service that every email needs doesn't work now. */
  private boolean send(Claimed email) {
    String messageId;
    try {
      var decision = gate.decide(new Caller.Worker(email.practice()), email.template().action());
      if (decision != Decision.ALLOWED) {
        throw new EmailRefusedException("The gate says " + decision);
      }
      if (email.recipient() == null) {
        throw new EmailRefusedException("There is nobody to send it to");
      }
      var text =
          email.secret() == null
              ? email.body()
              : Letter.withSecret(email.template(), email.body(), outbox.open(email.secret()));
      messageId = sender.send(new Email(from.value(), email.recipient(), email.subject(), text));
    } catch (TemporarilyUnavailableException e) {
      LOG.warnf("Email %s: try %d failed: %s", email.id(), email.number(), ErrorSummary.of(e));
      transactions.run(
          email.scope(),
          connection -> {
            if (email.number() >= MOST_TRIES) {
              fail(connection, email.id(), email.number());
            } else {
              tryAgain(connection, email);
            }
            return null;
          });
      return false;
    } catch (RuntimeException e) {
      LOG.errorf("Email %s can't be sent: %s", email.id(), ErrorSummary.of(e));
      transactions.run(
          email.scope(),
          connection -> {
            fail(connection, email.id(), email.number());
            return null;
          });
      return true;
    }
    transactions.run(
        email.scope(),
        connection -> {
          end(connection, email.id(), messageId);
          return null;
        });
    return true;
  }

  private static void take(Connection connection, UUID id, int tries, Instant until)
      throws SQLException {
    try (var change =
        connection.prepareStatement("UPDATE core.email SET tries = ?, due_at = ? WHERE id = ?")) {
      change.setInt(1, tries + 1);
      change.setObject(2, until.atOffset(ZoneOffset.UTC));
      change.setObject(3, id);
      change.executeUpdate();
    }
  }

  /** Changes nothing when the email was replaced, or when another worker took it since. */
  private void tryAgain(Connection connection, Claimed email) throws SQLException {
    var next = clock.instant().plus(WAITS.get(email.number() - 1));
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.email SET due_at = ?, try_failed = true
            WHERE id = ? AND state = 'WAITING' AND tries = ?\
            """)) {
      change.setObject(1, next.atOffset(ZoneOffset.UTC));
      change.setObject(2, email.id());
      change.setInt(3, email.number());
      change.executeUpdate();
    }
  }

  /** Like {@link #tryAgain}, only when it is still the same try. */
  private static void fail(Connection connection, UUID id, int tries) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.email SET state = 'FAILED', recipient = NULL, subject = NULL, body = NULL,
              closed_link = NULL
            WHERE id = ? AND state = 'WAITING' AND tries = ?\
            """)) {
      change.setObject(1, id);
      change.setInt(2, tries);
      change.executeUpdate();
    }
  }

  /** It was sent, whatever another worker does with it at this moment. */
  private static void end(Connection connection, UUID id, String messageId) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.email SET state = 'SENT', message_id = ?, recipient = NULL, subject = NULL,
              body = NULL, closed_link = NULL
            WHERE id = ? AND state = 'WAITING'\
            """)) {
      change.setString(1, messageId);
      change.setObject(2, id);
      change.executeUpdate();
    }
  }

  private static void delete(Connection connection, UUID id) throws SQLException {
    try (var change = connection.prepareStatement("DELETE FROM core.email WHERE id = ?")) {
      change.setObject(1, id);
      change.executeUpdate();
    }
  }

  /**
   * Keeps what the provider says about sent emails. In the same thread as {@link #sendDue}, so the
   * ID of an email is stored before anything about it is read.
   */
  public void readReports() {
    for (var report : reports.next()) {
      keep(report);
      reports.remove(report);
    }
  }

  /** One about an email that isn't there any more changes nothing. */
  private void keep(Report report) {
    var scope =
        transactions.run(
            PracticeScope.NONE, connection -> Lookups.sentEmail(connection, report.messageId()));
    if (scope.isEmpty()) {
      return;
    }
    transactions.run(
        scope.get(),
        connection -> {
          var earlier =
              List.of(EmailReports.Kind.values()).subList(0, report.kind().ordinal()).stream()
                  .map(Enum::name)
                  .toArray(String[]::new);
          try (var change =
              connection.prepareStatement(
                  """
                  UPDATE core.email SET report = ?
                  WHERE message_id = ? AND (report IS NULL OR report = ANY (?))\
                  """)) {
            change.setString(1, report.kind().name());
            change.setString(2, report.messageId());
            change.setArray(3, connection.createArrayOf("text", earlier));
            return change.executeUpdate();
          }
        });
  }
}
