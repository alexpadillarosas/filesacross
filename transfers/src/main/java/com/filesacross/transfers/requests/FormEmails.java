package com.filesacross.transfers.requests;

import com.filesacross.core.access.Grants;
import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.Links;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.ClosedSecret;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.GrantPurpose;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.EmailAddress;
import com.filesacross.core.signin.SecretToken;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Emails a form to whoever signs it, with a link of its own. The email says neither whom the form
 * is about nor which Old Practices it names, because the address can be a wrong one. What the link
 * opens, {@link EmailedForms} says.
 */
@ApplicationScoped
public class FormEmails implements ModuleEmails {

  static final Letter.Words WORDS =
      Letter.Words.beside(FormEmails.class, "form-email.en-AU.properties");

  /**
   * To one address within 24 hours, for all forms of the practice, so that nobody can flood
   * somebody through it. Enough for a family that shares one.
   */
  static final int MOST_TO_ONE_ADDRESS = 10;

  private final Transactions transactions;
  private final Grants grants;
  private final LinkKeys keys;
  private final Outbox outbox;
  private final Links links;
  private final History history;
  private final Clock clock;

  public FormEmails(
      Transactions transactions,
      Grants grants,
      LinkKeys keys,
      Outbox outbox,
      Links links,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.grants = grants;
    this.keys = keys;
    this.outbox = outbox;
    this.links = links;
    this.history = history;
    this.clock = clock;
  }

  /**
   * The link before it stops at once. A code on a screen goes on.
   *
   * @param typed where it goes. It is kept only with this email
   * @param seen the link of the last email that the page showed, or null when it showed none
   */
  public FormEmailResult send(
      PracticeScope scope, SignedIn who, UUID pack, String typed, UUID seen) {
    var token = SecretToken.next();
    var secret = outbox.close(links.toForm(token));
    return LimitedTime.run(
        transactions,
        scope,
        "A form to email",
        connection -> {
          if (PackRows.read(connection, pack).isEmpty()) {
            return new FormEmailResult.NotPossible(new CodeResult.NotFound());
          }
          PracticeLock.hold(connection, clock, who, Action.EMAIL_FORM);
          var refusal = SigningForms.refusalOf(SigningForms.held(connection, pack));
          if (refusal.isPresent()) {
            return new FormEmailResult.NotPossible(refusal.get());
          }
          if (!Objects.equals(FormEmailRows.newest(connection, pack), seen)) {
            return new FormEmailResult.EmailedMeanwhile();
          }
          var address = EmailAddress.of(typed);
          if (address.isEmpty()) {
            return new FormEmailResult.WrongAddress();
          }
          if (isRefused(connection, address.get().value())) {
            return new FormEmailResult.Refused();
          }
          var wait = waitUntil(connection, pack, address.get().value());
          if (wait.isPresent()) {
            return new FormEmailResult.Limit(wait.get());
          }
          outbox.removeWaiting(connection, Outbox.Subject.formToSign(pack));
          PackRows.saveCorrection(connection, pack, null);
          var link = grants.makeForEmail(connection, pack, who.person(), token);
          var now = clock.instant();
          var lastDay = FormLinkTime.of(connection, link.grant(), now).lastDay(now);
          FormEmailRows.add(
              connection, link.grant(), pack, address.get().value(), who.person(), now, lastDay);
          add(connection, pack, link, address.get().value(), lastDay, secret);
          return new FormEmailResult.Sent();
        });
  }

  /** When all limits allow the next one. Whoever asks holds the practice. */
  private Optional<Instant> waitUntil(Connection connection, UUID pack, String address)
      throws SQLException {
    var now = clock.instant();
    var most = SettingValues.count(connection, Setting.FORM_EMAILS_PER_PRACTICE);
    return Stream.of(
            grants.waitUntil(connection, GrantPurpose.SIGN_BY_EMAIL, pack),
            FormEmailRows.waitUntil(connection, now, address, MOST_TO_ONE_ADDRESS),
            FormEmailRows.waitUntil(connection, now, null, most))
        .flatMap(Optional::stream)
        .max(Instant::compareTo);
  }

  private boolean isRefused(Connection connection, String address) throws SQLException {
    return FormEmailRows.isRefused(connection, keys.hashesOfAddress(address));
  }

  /** The practice is what was checked last, never what somebody typed since. */
  private void add(
      Connection connection,
      UUID pack,
      Grants.Code link,
      String address,
      LocalDate lastDay,
      ClosedSecret secret)
      throws SQLException {
    var practice = Identities.standing(connection).lastChecked().identity();
    outbox.addFromPractice(
        connection,
        Outbox.Subject.formToSign(pack),
        Wordings.letter(
            connection,
            Template.FORM_TO_SIGN,
            Map.of(
                Field.PRACTICE_NAME,
                practice.name(),
                Field.PHONE,
                FormWords.grouped(practice.phone()),
                Field.DATE,
                Letter.date(lastDay)),
            WORDS),
        address,
        new Outbox.FromPractice(
            new EmailSender.Sender(RequestEmails.senderOf(practice.name()), practice.replyInbox()),
            link.grant()),
        secret,
        link.until());
  }

  @Override
  public Letter.Words words() {
    return WORDS;
  }

  @Override
  public boolean isFor(Template template) {
    return template == Template.FORM_TO_SIGN;
  }

  /**
   * Nobody gets a link that opens nothing, a day that is over, or an email where one was marked as
   * spam. While an Old Practice on the form must be corrected, it waits: the correction ends the
   * link, and without one it can be right again.
   */
  @Override
  public Validity validity(Connection connection, Sent email, String recipient)
      throws SQLException {
    if (!grants.isEmailedLive(connection, email.grant())
        || isTooLate(connection, email.grant())
        || isRefused(connection, recipient)) {
      return Validity.NO;
    }
    return SigningForms.isWaiting(PackRows.read(connection, email.subject()))
        ? Validity.YES
        : Validity.WAIT;
  }

  private boolean isTooLate(Connection connection, UUID grant) throws SQLException {
    var now = clock.instant();
    var time = FormLinkTime.of(connection, grant, now);
    return time.isOver(now)
        || time.today(now).isAfter(FormEmailRows.letter(connection, grant).lastDay());
  }

  @Override
  public void neverLeft(Connection connection, Sent email) throws SQLException {
    // Once the link has ended, nobody waits for it.
    if (grants.isEmailedLive(connection, email.grant())) {
      save(connection, email, whyNever(connection, email));
    }
  }

  /** What Staff can do about it comes first. */
  private FormEmailProblem whyNever(Connection connection, Sent email) throws SQLException {
    if (isRefused(connection, FormEmailRows.letter(connection, email.grant()).address())) {
      return FormEmailProblem.MARKED_BEFORE;
    }
    if (outbox.departureOf(connection, email.subject(), email.grant())
        == Outbox.Departure.UNKNOWN) {
      return FormEmailProblem.UNCLEAR;
    }
    return isTooLate(connection, email.grant())
        ? FormEmailProblem.TOO_LATE
        : FormEmailProblem.FAILED;
  }

  /** The link goes on, because some emails arrive all the same. */
  @Override
  public void reported(
      Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind)
      throws SQLException {
    var problem = FormEmailProblem.of(kind);
    if (problem.isEmpty()) {
      return;
    }
    if (problem.get() == FormEmailProblem.COMPLAINT) {
      var address = FormEmailRows.letter(connection, email.grant()).address();
      FormEmailRows.refuse(connection, keys.hashesOfAddress(address).getFirst(), clock.instant());
    }
    save(connection, email, problem.get());
  }

  private void save(Connection connection, Sent email, FormEmailProblem problem)
      throws SQLException {
    if (FormEmailRows.saveProblem(connection, email.grant(), problem, clock.instant())) {
      var details = new ArrayList<>(List.of(Detail.of(Detail.Name.REASON, problem)));
      if (!email.grant().equals(FormEmailRows.newest(connection, email.subject()))) {
        details.add(Detail.of(Detail.Name.CHOICE, RequestEmails.WhichSending.EARLIER));
      }
      history.record(
          connection,
          HistoryEvent.SIGNING_LINK_RETURNED,
          Actor.JOB,
          email.subject(),
          details.toArray(Detail[]::new));
    }
  }
}
