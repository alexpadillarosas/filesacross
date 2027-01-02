package com.filesacross.transfers.requests;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.files.FilePurpose;
import com.filesacross.core.files.FileVault;
import com.filesacross.core.files.FileVault.NewFile;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.SigningDevice;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.pages.PageCodes;
import com.filesacross.core.pages.PageCodes.Confirmation;
import com.filesacross.core.pages.PublicPages;
import com.filesacross.core.pages.PublicPages.OpenPage;
import com.filesacross.core.pages.PublicPages.Visit;
import com.filesacross.core.signin.EmailAddress;
import jakarta.enterprise.context.ApplicationScoped;
import java.net.InetAddress;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Signs the form on the public page (AD-15). Everything is made at once: what was signed, with its
 * file, and a Request for each Old Practice, which waits until the practice has checked it. Until
 * then nothing is stored of the form, and the practice hears nothing.
 *
 * <p>Whoever signs has confirmed the email address on the form with a code, in the same browser and
 * for this one form. That counts once. So however often somebody presses, and wherever it stops in
 * between, there is one form or none. What was signed first counts: whoever sends something else as
 * the same form later is told that.
 *
 * <p>Nobody holds the practice here. Locks are taken in the order page, SigningPack, Requests,
 * file, visit, and what was confirmed.
 */
@ApplicationScoped
public class PublicSigning {

  /** Until another stranger has stored a file. */
  private static final Duration LONGEST_WAIT = Duration.ofSeconds(1);

  private final PublicPages pages;
  private final PageCodes codes;
  private final PublicForms forms;
  private final FileVault files;
  private final RequestLifecycle lifecycle;
  private final PublicFormEmails emails;
  private final History history;
  private final Clock clock;

  /**
   * Strangers never have more than one place at the store, so the others stay for the practices.
   */
  private final Semaphore storing = new Semaphore(1, true);

  public PublicSigning(
      PublicPages pages,
      PageCodes codes,
      PublicForms forms,
      FileVault files,
      RequestLifecycle lifecycle,
      PublicFormEmails emails,
      History history,
      Clock clock) {
    this.pages = pages;
    this.codes = codes;
    this.forms = forms;
    this.files = files;
    this.lifecycle = lifecycle;
    this.emails = emails;
    this.history = history;
    this.clock = clock;
  }

  /** What became of it. */
  public sealed interface Answer {

    /** Now, or exactly this form before by the same browser. */
    record Signed() implements Answer {}

    /** This form was signed before, and said something else then. That one counts. */
    record SignedBefore() implements Answer {}

    /** The address on the form isn't confirmed, or not any more. */
    record NeedsCode() implements Answer {}

    /**
     * @param wrong as when the form was checked
     */
    record WrongDetails(List<WrongPublicForm> wrong) implements Answer {}

    /**
     * The form says something else than what was read.
     *
     * @param now what it says
     */
    record Changed(PublicForms.Answer.Ready now) implements Answer {}

    /**
     * @param wrong everything that is missing
     */
    record NotSignedYet(Set<WrongSignature> wrong) implements Answer {}

    /** Too many were begun within a short time and not finished. */
    record TooManyTries() implements Answer {}
  }

  /**
   * What is stored outside of any transaction.
   *
   * @param at the moment of the signature, as the file says it
   */
  private record Prepared(NewFile file, Instant at, Confirmation confirmation) {}

  /**
   * @param refusal why it can't be signed like this, or null. Then the others are there
   */
  private record Ready(Confirmation confirmation, FormText text, FormFacts facts, Answer refusal) {

    private static Ready not(Answer refusal) {
      return new Ready(null, null, null, refusal);
    }
  }

  /**
   * Signs the form. As in {@link SigningForms#sign}, the file is stored first, outside of any
   * transaction. Then one transaction checks everything again and makes all of it, or nothing.
   *
   * @param typed all of the form, from which the text is made anew
   * @return nothing when the page isn't open in this browser any more, or can't be used
   * @throws TemporarilyUnavailableException when it couldn't be stored. Then nothing was signed,
   *     and it can be tried again
   */
  public Optional<Answer> sign(
      Visit visit,
      String browser,
      PublicForms.Typed typed,
      GivenSignature given,
      InetAddress network) {
    // Not a search, because whoever signs says what they have read already.
    var answer = sign(visit, browser, typed, given, true);
    if (!(answer.orElse(null) instanceof Answer.Changed)) {
      return answer;
    }
    // To say what it says now is one. And for whoever had too many of them, the form that was read
    // has only words.
    var canCompare = pages.withPlace(() -> forms.canCompare(visit, typed.oldPractices(), network));
    return sign(visit, browser, typed, given, canCompare);
  }

  private Optional<Answer> sign(
      Visit visit,
      String browser,
      PublicForms.Typed typed,
      GivenSignature given,
      boolean canCompare) {
    var prepared = new Prepared[1];
    var refused =
        pages.withPlace(() ->
            pages.<Optional<Answer>>change(
                visit,
                browser,
                Action.USE_PUBLIC_PAGE,
                (connection, page) -> {
                  var ready = compare(connection, page, visit, typed, given, canCompare);
                  if (ready.refusal() != null) {
                    return Optional.of(ready.refusal());
                  }
                  page.stay();
                  // Held, so that the limit of the files is exact.
                  var confirmation =
                      codes.confirmation(
                          connection, visit.id(), typed.form(), signerOf(ready.facts()), true);
                  if (confirmation.isEmpty()) {
                    return Optional.of(unconfirmed(connection, visit, typed, given));
                  }
                  // Before the work of making it.
                  if (!files.canBegin(connection, confirmation.get().pack())) {
                    return Optional.of(new Answer.TooManyTries());
                  }
                  var file = begin(connection, confirmation.get(), ready, given);
                  if (file.isEmpty()) {
                    return Optional.of(new Answer.TooManyTries());
                  }
                  prepared[0] = file.get();
                  return Optional.empty();
                }));
    if (refused.isEmpty()) {
      return Optional.empty();
    }
    if (refused.get().isPresent()) {
      return refused.get();
    }
    store(prepared[0].file());
    return pages.withPlace(() ->
        pages.change(
            visit,
            browser,
            Action.USE_PUBLIC_PAGE,
            (connection, page) -> {
              var ready = compare(connection, page, visit, typed, given, canCompare);
              return ready.refusal() == null
                  ? finish(connection, page, visit, typed.form(), prepared[0], ready, given)
                  : ready.refusal();
            }));
  }

  /** Without a place of the public pages, because it can be slow and needs no connection. */
  private void store(NewFile file) {
    try {
      if (!storing.tryAcquire(LONGEST_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
        throw new TemporarilyUnavailableException("Another form of a public page is being stored");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new TemporarilyUnavailableException("Interrupted while waiting", e);
    }
    try {
      files.store(file);
    } finally {
      storing.release();
    }
  }

  private Optional<Prepared> begin(
      Connection connection, Confirmation confirmation, Ready ready, GivenSignature given)
      throws SQLException {
    var now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
    var content =
        SignedFormFile.of(
            ready.text(),
            ready.facts().who(),
            given,
            SigningDevice.PUBLIC_PAGE,
            confirmation.pack(),
            now,
            TimeZones.zone(connection));
    return files
        .begin(connection, FilePurpose.SIGNED_FORM, confirmation.pack(), content)
        .map(file -> new Prepared(file, now, confirmation));
  }

  /**
   * Makes the text anew, with everything as it is now, and compares it with what was read. What is
   * wrong without that is said before the Directory is asked.
   */
  private Ready compare(
      Connection connection,
      OpenPage page,
      Visit visit,
      PublicForms.Typed typed,
      GivenSignature given,
      boolean canCompare)
      throws SQLException {
    var before = before(connection, visit, typed.form(), given);
    if (before.isPresent()) {
      return Ready.not(before.get());
    }
    var signer = typed.who().signer();
    var address = EmailAddress.of(signer == null ? typed.email() : signer.email());
    var confirmation =
        address.isEmpty()
            ? Optional.<Confirmation>empty()
            : codes.confirmation(connection, visit.id(), typed.form(), address.get(), false);
    if (confirmation.isEmpty()) {
      return Ready.not(unconfirmed(connection, visit, typed, given));
    }
    if (!page.allowsWhenConfirmed(Action.SIGN_ON_PUBLIC_PAGE)) {
      throw page.close();
    }
    // Nothing when something in the form is wrong, which is said below.
    var name = forms.signer(connection, typed);
    if (name.isPresent()) {
      var wrong = given.wrong(one -> PackRows.isSameName(connection, one, name.get()));
      if (!wrong.isEmpty()) {
        return Ready.not(new Answer.NotSignedYet(wrong));
      }
    }
    return switch (forms.check(connection, typed, canCompare)) {
      case PublicForms.Answer.Wrong(var wrong) -> Ready.not(new Answer.WrongDetails(wrong));
      case PublicForms.Answer.Ready now -> {
        if (!signerOf(now.facts()).equals(address.get())) {
          throw new IllegalStateException("The form has another address than the confirmed one");
        }
        yield now.text().fingerprint().equals(given.fingerprint())
            ? new Ready(confirmation.get(), now.text(), now.facts(), null)
            : Ready.not(new Answer.Changed(now));
      }
    };
  }

  /** When this browser has signed the form already. */
  private Optional<Answer> before(
      Connection connection, Visit visit, UUID form, GivenSignature given) throws SQLException {
    return codes
        .signed(connection, visit.id(), form)
        .map(fingerprint ->
            fingerprint.equals(given.fingerprint())
                ? new Answer.Signed()
                : new Answer.SignedBefore());
  }

  /** It can also have been used since somebody looked. */
  private Answer unconfirmed(
      Connection connection, Visit visit, PublicForms.Typed typed, GivenSignature given)
      throws SQLException {
    return before(connection, visit, typed.form(), given).orElseGet(Answer.NeedsCode::new);
  }

  /** The address of whoever signs. Without it, the form is wrong. */
  private static EmailAddress signerOf(FormFacts facts) {
    return new EmailAddress(
        facts.who() instanceof WhoSigns.SomeoneElse other
            ? other.email()
            : facts.patient().email());
  }

  private Answer finish(
      Connection connection,
      OpenPage page,
      Visit visit,
      UUID form,
      Prepared prepared,
      Ready ready,
      GivenSignature given)
      throws SQLException {
    if (!prepared.confirmation().equals(ready.confirmation())) {
      // Another code was entered meanwhile, and the file belongs to the one before.
      throw new TemporarilyUnavailableException("A form was confirmed again while it was signed");
    }
    var pack = prepared.confirmation().pack();
    var facts = ready.facts();
    if (!PackRows.addSigned(connection, pack, facts.patient(), form, prepared.at())) {
      // Whoever was first has finished by now. When that was another browser, nobody can tell
      // whether it said the same. An ID that was made by chance says nothing about anybody.
      return before(connection, visit, form, given).orElseGet(Answer.SignedBefore::new);
    }
    var typed = facts.oldPractices().stream().filter(NamedPractice::isTyped).toList();
    TypedRecipients.add(connection, pack, typed);
    lifecycle.startFromWebsite(
        connection,
        pack,
        facts.oldPractices().stream().filter(one -> !one.isTyped()).map(NamedPractice::id).toList(),
        typed.stream().map(NamedPractice::id).toList());
    if (!files.keep(connection, prepared.file())) {
      // Everything is undone.
      throw new TemporarilyUnavailableException("A signed form came too late to be kept");
    }
    var who = facts.who();
    SignedFormRows.add(
        connection,
        pack,
        prepared.file().id(),
        given.method(),
        SigningDevice.PUBLIC_PAGE,
        ready.text().words(),
        prepared.at(),
        who instanceof WhoSigns.Patient(var helper) ? helper : null);
    if (who instanceof WhoSigns.SomeoneElse signer) {
      SignerRows.add(connection, pack, signer);
    }
    history.record(
        connection,
        HistoryEvent.SIGNING_FINISHED,
        Actor.VISITOR,
        pack,
        Detail.of(Detail.Name.DEVICE, SigningDevice.PUBLIC_PAGE),
        Detail.of(Detail.Name.METHOD, given.method()),
        Detail.of(Detail.Name.SIGNER, who.kind()));
    emails.add(connection, pack, signerOf(facts).value());
    page.stay();
    if (!codes.use(connection, prepared.confirmation(), given.fingerprint())) {
      throw new TemporarilyUnavailableException("What was confirmed is gone");
    }
    return new Answer.Signed();
  }
}
