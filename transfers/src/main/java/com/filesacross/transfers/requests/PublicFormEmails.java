package com.filesacross.transfers.requests;

import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.identity.Identities;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/**
 * Tells whoever signed on the public page that the practice has the form, and that nothing was sent
 * yet. It says neither whom the form is about nor which Old Practices it names.
 */
@ApplicationScoped
public class PublicFormEmails implements ModuleEmails {

  /**
   * No time ends it, also when the practice is suspended for long: only what became of the form,
   * see {@link #validity}. A hundred years, because every email has an end.
   */
  private static final Duration LONGEST_WAIT = Duration.ofDays(36_500);

  private final LinkKeys keys;
  private final Outbox outbox;
  private final Clock clock;

  public PublicFormEmails(LinkKeys keys, Outbox outbox, Clock clock) {
    this.keys = keys;
    this.outbox = outbox;
    this.clock = clock;
  }

  /**
   * One for each form. The practice is what was checked last, as on the form.
   *
   * @param address that was confirmed
   */
  void add(Connection connection, UUID pack, String address) throws SQLException {
    var practice = Identities.standing(connection).lastChecked().identity();
    outbox.addFromPractice(
        connection,
        Outbox.Subject.pageFormSigned(pack),
        Wordings.letter(
            connection,
            Template.PAGE_FORM_SIGNED,
            Map.of(
                Field.PRACTICE_NAME,
                practice.name(),
                Field.PHONE,
                FormWords.grouped(practice.phone())),
            FormEmails.WORDS),
        address,
        new Outbox.FromPractice(
            new EmailSender.Sender(RequestEmails.senderOf(practice.name()), practice.replyInbox()),
            null),
        clock.instant().plus(LONGEST_WAIT));
  }

  @Override
  public Letter.Words words() {
    return FormEmails.WORDS;
  }

  @Override
  public boolean isFor(Template template) {
    return template == Template.PAGE_FORM_SIGNED;
  }

  /**
   * It says that nothing was sent yet. So it leaves only while one of the Requests still waits for
   * the practice. And nobody gets one where an email of this practice was marked as spam.
   */
  @Override
  public Validity validity(Connection connection, Sent email, String recipient)
      throws SQLException {
    return RequestRows.isAnyFromWebsite(connection, email.subject())
            && !FormEmailRows.isRefused(connection, keys.hashesOfAddress(recipient))
        ? Validity.YES
        : Validity.NO;
  }

  /** The page said the same, so nobody waits for it. */
  @Override
  public void neverLeft(Connection connection, Sent email) {
    // Nothing to do.
  }

  @Override
  public void reported(
      Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind)
      throws SQLException {
    if (kind != EmailReports.Kind.COMPLAINT) {
      return;
    }
    var pack = PackRows.read(connection, email.subject());
    if (pack.isPresent()) {
      var form = pack.get().signedForm();
      var signer = form == null ? null : new SignedWith.Screen(form).signer();
      var address = signer == null ? pack.get().patient().email() : signer.email();
      if (address != null) {
        FormEmailRows.refuse(connection, keys.hashesOfAddress(address).getFirst(), clock.instant());
      }
    }
  }
}
