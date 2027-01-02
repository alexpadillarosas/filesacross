package com.filesacross.core.email;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailReports.Report;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailSender.Sender;
import com.filesacross.core.email.ModuleEmails.Validity;
import com.filesacross.core.email.Outbox.ClosedSecret;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.PracticeState;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.signin.SuperAdminAccount;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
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

  /** After so many it looks again what is due, because somebody can wait for a newer one. */
  static final int AT_ONCE = 5;

  /** After an email couldn't even be looked at. Somebody can wait for it. */
  static final Duration AFTER_FAULT = Duration.ofMinutes(1);

  /**
   * Without a link, but still right after a suspension. Its own time runs on meanwhile, so it never
   * leaves when it is no news any more.
   */
  private static final Set<Template> WAITS_FOR_PRACTICE =
      EnumSet.of(
          Template.REQUEST_ANSWERED,
          Template.REQUEST_ENDED,
          Template.FILES_NEED_ANSWER,
          Template.FILES_NOT_ACCEPTED,
          Template.FILES_DELETED,
          Template.FILES_GONE,
          Template.CHECK_DELAYED,
          Template.SENDING_RECEIPT,
          Template.SENDING_RECEIPT_INCOMPLETE,
          Template.CHECK_DELAYED_FOR_PRACTICE,
          Template.RECORD_ARRIVED,
          Template.PAGE_FORM_SIGNED,
          Template.DELIVERY_RECEIPT,
          Template.DELIVERY_RECEIPT_COPY,
          Template.FILES_DELETED_SOON,
          Template.PERSON_SENT,
          Template.PERSON_ARRIVED,
          Template.PERSON_PROBLEM,
          Template.PERSON_WITHDRAWN,
          Template.FILES_BLOCKED,
          Template.FILES_BLOCKED_FOR_PRACTICE);

  /** Until an email that can't leave now is looked at again. */
  static final Duration LOOK_AGAIN = Duration.ofMinutes(15);

  /** SQL: nothing tries it any more, and nothing of what it said stays. */
  static final String FINISH =
      """
      UPDATE core.email SET state = 'FAILED', recipient = NULL, subject = NULL, body = NULL,
        closed_link = NULL, sender_name = NULL, reply_to = NULL\
      """;

  /**
   * @param recipient null when it is for the Super Admin or the Reply Inbox and there is none
   * @param secret null when the email holds none that waits with it
   * @param ofModule null unless a module must hear what becomes of it
   * @param link null unless its link is made only now
   * @param from null unless a practice sends it through us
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
      ModuleEmails.Sent ofModule,
      Link link,
      Sender from,
      int number) {}

  /**
   * @param version of the key that makes it
   */
  private record Link(UUID grant, int version) {}

  private final Transactions transactions;
  private final Outbox outbox;
  private final EmailSender sender;
  private final EmailReports reports;
  private final SendingAddress from;
  private final UploadLinks links;
  private final Instance<ModuleEmails> modules;
  private final Gate gate;
  private final Clock clock;
  private volatile boolean stopping;

  public EmailWorker(
      Transactions transactions,
      Outbox outbox,
      EmailSender sender,
      EmailReports reports,
      SendingAddress from,
      UploadLinks links,
      @Any Instance<ModuleEmails> modules,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.outbox = outbox;
    this.sender = sender;
    this.reports = reports;
    this.from = from;
    this.links = links;
    this.modules = modules;
    this.gate = gate;
    this.clock = clock;
  }

  /** The email under way is finished, and no other one begins. */
  public void stop() {
    stopping = true;
  }

  /**
   * Tries what is due, each one on its own. The codes and links that people wait for come first,
   * also those that are added meanwhile. It ends early when the server stops, when it takes long,
   * or when a service doesn't work, which the others would only find out again. The rest stays due.
   */
  public void sendDue() {
    var end = clock.instant().plus(LONGEST_RUN);
    // One that the database can't change stays due, and is tried only once.
    var tried = new HashSet<UUID>();
    List<Lookups.Due> next;
    do {
      next =
          transactions
              .run(PracticeScope.NONE, connection -> Lookups.dueEmails(connection, clock.instant()))
              .stream()
              .filter(one -> !tried.contains(one.id()))
              .limit(AT_ONCE)
              .toList();
      for (var one : next) {
        if (stopping || !clock.instant().isBefore(end)) {
          return;
        }
        tried.add(one.id());
        try {
          var claimed = claimOrPutBack(one);
          if (claimed.isPresent() && !send(claimed.get())) {
            return;
          }
        } catch (RuntimeException e) {
          // The others don't wait for it. It comes again when its claim runs out.
          LOG.errorf("Email %s: the database failed: %s", one.id(), ErrorSummary.of(e));
        }
      }
    } while (!next.isEmpty());
  }

  /**
   * One that nobody can even look at goes behind the others. Otherwise it would stay the first one
   * for ever, and enough of them would keep every other email back.
   */
  private Optional<Claimed> claimOrPutBack(Lookups.Due due) {
    try {
      return claim(due);
    } catch (RuntimeException e) {
      LOG.errorf("Email %s couldn't be looked at: %s", due.id(), ErrorSummary.of(e));
      transactions.run(
          due.scope(),
          connection -> {
            putBack(connection, due.id());
            return null;
          });
      return Optional.empty();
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
        email.ofModule(),
        email.link(),
        email.from(),
        email.number());
  }

  /** Nothing when another worker has it, when it isn't valid any more, or after the last try. */
  private Optional<Claimed> claim(Connection connection, Lookups.Due due) throws SQLException {
    var now = clock.instant();
    try (var question =
        connection.prepareStatement(
            """
            SELECT e.template, e.recipient, e.subject, e.body, e.closed_link,
              -- As long as its link: later by the time that the practice was suspended or its basis held up.
              CASE WHEN e.grant_id IS NULL THEN e.valid_until
                ELSE core.end_with_stops(g.made_at, e.valid_until, ?, g.basis) END, e.tries,
              g.subject_id, g.id, e.sender_name, e.reply_to,
              g.key_version, g.token_hash, e.grant_id IS NOT NULL, e.access_code_id, e.about_id
            FROM core.email e LEFT JOIN core.access_code c ON c.id = e.access_code_id
              LEFT JOIN core.access_grant g ON g.id = coalesce(e.grant_id, c.grant_id)
            WHERE e.id = ? AND e.state = 'WAITING' AND e.due_at <= ?
            FOR UPDATE OF e SKIP LOCKED\
            """)) {
      question.setObject(1, now.atOffset(ZoneOffset.UTC));
      question.setObject(2, due.id());
      question.setObject(3, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return Optional.empty();
        }
        var template = Template.valueOf(answer.getString(1));
        var grant = answer.getObject(9, UUID.class);
        // A code for a link belongs to the same grant, but the link isn't in its email.
        var isWithLink = answer.getBoolean(14);
        // It waits with the email. Otherwise it is made again.
        var closed = answer.getBytes(5);
        var isLinkMade = isWithLink && closed == null;
        // What it says itself comes first: one with a link can be about less than the link is for.
        var about = answer.getObject(answer.getObject(16) == null ? 8 : 16, UUID.class);
        var email =
            isOfModule(template, grant)
                ? new ModuleEmails.Sent(
                    due.id(), template, about, grant, answer.getObject(15, UUID.class))
                : null;
        var practice = PracticeStates.current(connection);
        // Before anything is asked about its time, which doesn't run meanwhile.
        if (isWithLink && isSuspended(practice, template)) {
          postpone(connection, due.id(), now.plus(LOOK_AGAIN));
          return Optional.empty();
        }
        var tries = answer.getInt(7);
        if (!now.isBefore(answer.getObject(6, OffsetDateTime.class).toInstant())) {
          giveUp(connection, due.id(), tries, template, email);
          return Optional.empty();
        }
        if (tries >= MOST_TRIES) {
          // The worker stopped during the last try.
          fail(connection, due.id(), tries, false, template, email);
          return Optional.empty();
        }
        if (WAITS_FOR_PRACTICE.contains(template) && isSuspended(practice, template)) {
          postpone(connection, due.id(), now.plus(LOOK_AGAIN));
          return Optional.empty();
        }
        if (email != null) {
          var validity = validity(connection, template, practice, email, answer.getString(2));
          // Most of the time of a code would be over when it is looked at again.
          var isCode = email.code() != null || template == Template.PAGE_CODE;
          switch (validity == Validity.WAIT && isCode ? Validity.NO : validity) {
            case YES -> {
              // Below.
            }
            case WAIT -> {
              postpone(connection, due.id(), now.plus(LOOK_AGAIN));
              return Optional.empty();
            }
            case NO -> {
              giveUp(connection, due.id(), tries, template, email);
              return Optional.empty();
            }
          }
          if (isLinkMade && !links.canMake(grant, answer.getInt(12), answer.getBytes(13))) {
            // No fault of this email, and only those with the same key have it.
            LOG.errorf("Email %s waits, because the key of its link is missing or wrong", due.id());
            postpone(connection, due.id(), now.plus(LOOK_AGAIN));
            return Optional.empty();
          }
        }
        var words =
            email == null
                ? Optional.<Letter>empty()
                : moduleOf(template).wordsNow(connection, email);
        take(connection, due.id(), tries, now.plus(CLAIM));
        return Optional.of(
            new Claimed(
                due.id(),
                due.scope(),
                practice,
                template,
                template.audience() == Audience.REPLY_INBOX
                    ? Identities.inboxForNotices(connection).orElse(null)
                    : answer.getString(2),
                words.isPresent() ? words.get().subject() : answer.getString(3),
                words.isPresent() ? words.get().body() : answer.getString(4),
                closed == null ? null : new ClosedSecret(due.id(), closed),
                email,
                isLinkMade ? new Link(grant, answer.getInt(12)) : null,
                template.isFromPractice()
                    ? new Sender(answer.getString(10), answer.getString(11))
                    : null,
                tries + 1));
      }
    }
  }

  /**
   * Whether an email about something of a module can leave now. A suspended practice only makes it
   * wait, because it can still be right afterwards. Every other refusal of the gate, and every one
   * for another kind of email, ends it in {@link #send}.
   */
  private Validity validity(
      Connection connection,
      Template template,
      PracticeState practice,
      ModuleEmails.Sent email,
      String recipient)
      throws SQLException {
    return isSuspended(practice, template)
        ? Validity.WAIT
        : moduleOf(template).validity(connection, email, recipient);
  }

  private boolean isSuspended(PracticeState practice, Template template) {
    return gate.decide(new Caller.Worker(practice), template.action())
        == Decision.PRACTICE_SUSPENDED;
  }

  private ModuleEmails moduleOf(Template template) {
    return findModule(template)
        .orElseThrow(() -> new IllegalStateException("No module knows " + template));
  }

  private Optional<ModuleEmails> findModule(Template template) {
    return modules.stream().filter(module -> module.isFor(template)).findFirst();
  }

  /**
   * Whether a module must be asked and told about it: always when it brings a link or a code of a
   * grant, and otherwise when one knows its kind.
   */
  private boolean isOfModule(Template template, UUID grant) {
    return grant != null || findModule(template).isPresent();
  }

  /** Only when nobody could take it meanwhile. */
  private void putBack(Connection connection, UUID id) throws SQLException {
    var now = clock.instant();
    try (var change =
        connection.prepareStatement(
            "UPDATE core.email SET due_at = ? WHERE id = ? AND state = 'WAITING' AND due_at <= ?")) {
      change.setObject(1, now.plus(AFTER_FAULT).atOffset(ZoneOffset.UTC));
      change.setObject(2, id);
      change.setObject(3, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  private static void postpone(Connection connection, UUID id, Instant until) throws SQLException {
    try (var change =
        connection.prepareStatement("UPDATE core.email SET due_at = ? WHERE id = ?")) {
      change.setObject(1, until.atOffset(ZoneOffset.UTC));
      change.setObject(2, id);
      change.executeUpdate();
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
      messageId =
          sender.send(
              new Email(
                  from.value(), email.recipient(), email.subject(), textOf(email), email.from()));
    } catch (TemporarilyUnavailableException e) {
      LOG.warnf("Email %s: try %d failed: %s", email.id(), email.number(), ErrorSummary.of(e));
      transactions.run(
          email.scope(),
          connection -> {
            if (email.number() >= MOST_TRIES) {
              fail(connection, email, false);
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
            // After any other fault, nobody knows whether it has left.
            fail(connection, email, e instanceof EmailRefusedException);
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

  private String textOf(Claimed email) {
    if (email.link() != null) {
      var link = links.linkOf(email.link().grant(), email.link().version());
      return Letter.withSecret(email.template(), email.body(), link);
    }
    return email.secret() == null
        ? email.body()
        : Letter.withSecret(email.template(), email.body(), outbox.open(email.secret()));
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
  private void fail(Connection connection, Claimed email, boolean isRefused) throws SQLException {
    fail(connection, email.id(), email.number(), isRefused, email.template(), email.ofModule());
  }

  /**
   * @param isRefused whether this try surely sent nothing
   * @param ofModule null unless a module must hear of it
   */
  private void fail(
      Connection connection,
      UUID id,
      int tries,
      boolean isRefused,
      Template template,
      ModuleEmails.Sent ofModule)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            FINISH
                + ", refused_tries = refused_tries + ?"
                + " WHERE id = ? AND state = 'WAITING' AND tries = ?")) {
      change.setInt(1, isRefused ? 1 : 0);
      change.setObject(2, id);
      change.setInt(3, tries);
      if (change.executeUpdate() == 1 && ofModule != null) {
        moduleOf(template).neverLeft(connection, ofModule);
      }
    }
  }

  /**
   * It was sent, whatever another worker does with it at this moment. When it is due stays as
   * {@link #take} wrote it, and {@link Outbox#toPersons} finds out from that when it left.
   */
  private static void end(Connection connection, UUID id, String messageId) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.email SET state = 'SENT', message_id = ?, recipient = NULL, subject = NULL,
              body = NULL, closed_link = NULL, sender_name = NULL, reply_to = NULL
            WHERE id = ? AND state = 'WAITING'\
            """)) {
      change.setString(1, messageId);
      change.setObject(2, id);
      change.executeUpdate();
    }
  }

  /**
   * It isn't valid any more, or too late. Its row stays only when another business can have got it.
   *
   * @param tries that were made
   * @param ofModule as above
   */
  private void giveUp(
      Connection connection, UUID id, int tries, Template template, ModuleEmails.Sent ofModule)
      throws SQLException {
    if (ofModule != null) {
      moduleOf(template).neverLeft(connection, ofModule);
    }
    try (var change =
        connection.prepareStatement(
            (tries > 0 && template.isFromPractice() ? FINISH : "DELETE FROM core.email")
                + " WHERE id = ?")) {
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
      try {
        keep(report);
        reports.remove(report);
      } catch (RuntimeException e) {
        // It stays, so it comes again. The others don't wait for it.
        LOG.errorf("A report about an email couldn't be kept: %s", ErrorSummary.of(e));
      }
    }
  }

  /**
   * One about an email that isn't there any more changes nothing. A module that the email belongs
   * to hears of it in the same transaction, so what follows from it is never forgotten.
   */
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
                  WITH before AS (
                    SELECT id, report FROM core.email WHERE message_id = ? FOR UPDATE)
                  UPDATE core.email e SET report = ? FROM before b
                  WHERE e.id = b.id AND (b.report IS NULL OR b.report = ANY (?))
                  RETURNING e.template, b.report, coalesce(e.grant_id, (
                    SELECT grant_id FROM core.access_code WHERE id = e.access_code_id)),
                    e.access_code_id, e.about_id, e.id\
                  """)) {
            change.setString(1, report.messageId());
            change.setString(2, report.kind().name());
            change.setArray(3, connection.createArrayOf("text", earlier));
            try (var answer = change.executeQuery()) {
              if (!answer.next()) {
                return null;
              }
              var template = Template.valueOf(answer.getString(1));
              var grant = answer.getObject(3, UUID.class);
              if (isOfModule(template, grant)) {
                var before = answer.getString(2);
                var about = answer.getObject(5, UUID.class);
                moduleOf(template)
                    .reported(
                        connection,
                        new ModuleEmails.Sent(
                            answer.getObject(6, UUID.class),
                            template,
                            about == null
                                ? links.find(connection, grant).orElseThrow().subject()
                                : about,
                            grant,
                            answer.getObject(4, UUID.class)),
                        before == null ? null : EmailReports.Kind.valueOf(before),
                        report.kind());
              }
            }
            return null;
          }
        });
  }
}
