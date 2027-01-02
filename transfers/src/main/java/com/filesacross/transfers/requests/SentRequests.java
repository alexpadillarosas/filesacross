package com.filesacross.transfers.requests;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.files.FileKind;
import com.filesacross.core.files.FileVault;
import com.filesacross.core.files.FileVault.KeptFile;
import com.filesacross.core.files.ScanStore.Content;
import com.filesacross.core.files.Scans;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.RunningTries;
import com.filesacross.transfers.directory.Directory;
import com.filesacross.transfers.pdf.SignedFormPrinter;
import com.filesacross.transfers.requests.RequestLinks.Held;
import com.filesacross.transfers.requests.RequestLinks.OpenVisit;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.jboss.logging.Logger;

/**
 * Shows an Old Practice the Request that it has open, and gives it the copy of the Signed Form.
 *
 * <p>The store can be slow, so it is asked between two transactions. The second one asks everything
 * again: whoever lost the right to see it meanwhile gets nothing, and nothing is recorded.
 */
@ApplicationScoped
public class SentRequests {

  private static final Logger LOG = Logger.getLogger(SentRequests.class);

  /** For the log. */
  private static final String WHAT = "Showing a Request to an old practice";

  private static final Duration DAY = Duration.ofDays(1);

  /** For one Request within a day. Far more than anybody needs, so it stops only programs. */
  private static final int MOST_COPIES = 100;

  /** For a place to make a PDF. Longer than making several. */
  private static final Duration LONGEST_WAIT = Duration.ofSeconds(5);

  /**
   * For each link, because the store has few places for everybody. A download keeps its place until
   * the PDF is made, so one link can't fill the queue for that either.
   */
  private final RunningTries<UUID> reading = new RunningTries<>(1);

  /** Making a PDF needs much memory, so there is one at a time. */
  private final Semaphore making = new Semaphore(1, true);

  /** Whose form can't be read. The log says it once, and each program that starts says it again. */
  private final Set<UUID> notReadable = ConcurrentHashMap.newKeySet();

  private final Transactions transactions;
  private final RequestLinks links;
  private final StoredForms files;
  private final Scans scans;
  private final SignedFormPrinter printer;
  private final ReminderPlans reminders;
  private final History history;
  private final Clock clock;

  public SentRequests(
      Transactions transactions,
      RequestLinks links,
      FileVault files,
      Scans scans,
      SignedFormPrinter printer,
      ReminderPlans reminders,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.links = links;
    this.files = new StoredForms(files, history);
    this.scans = scans;
    this.printer = printer;
    this.reminders = reminders;
    this.history = history;
    this.clock = clock;
  }

  /**
   * What must be read, as the first transaction found it.
   *
   * @param entry that the form names. Its name stands on the copy, because it is what was signed
   * @param sameAs the name of the entry that it was sent to, when that is another one, or null
   * @param kept null when it isn't there
   * @param file null when it isn't there either, or is known to be another one. One on paper is
   *     here in any case
   * @param isOnPaper whether it is the scan of a form that somebody signed on paper
   */
  private record Asked(
      UUID pack,
      UUID entry,
      String reference,
      String oldPractice,
      String sameAs,
      UUID kept,
      KeptFile file,
      boolean isOnPaper) {}

  /** What the store said. */
  private enum Answer {
    /** It wasn't asked, because the file is missing or known to be another one. */
    NOT_ASKED,
    FITS,
    CHANGED,
    /** Nobody knows. */
    NONE
  }

  /**
   * @param copy null unless there is one to show
   */
  private record Read(Answer answer, FormCopy copy) {

    /** It is a mistake of ours, and nobody changed anything. */
    boolean isNotReadable(Asked asked) {
      return asked.kept() == null || answer == Answer.FITS && copy == null;
    }
  }

  /**
   * @param pdf null unless there is a copy
   */
  private record Printed(Read read, byte[] pdf) {}

  /** Nothing when it isn't open in this browser any more, whatever the reason. */
  public Optional<SentRequest> see(OpenVisit visit, String visiting) {
    var action = Action.SEE_WHAT_WAS_SENT;
    var found =
        run(
            visit.scope(),
            connection -> {
              var held = links.held(connection, visit, visiting, action);
              return held.isEmpty()
                  ? Optional.<Asked>empty()
                  : Optional.of(ask(connection, held.get()));
            });
    if (found.isEmpty()) {
      return Optional.empty();
    }
    var asked = found.get();
    // Only whoever opens the scan needs all of it, so nobody waits here until it was compared.
    var read =
        asked.isOnPaper()
            ? new Read(Answer.NONE, null)
            : readIfPossible(visit.caller().grant(), asked);
    var form =
        read.copy() == null
            ? null
            : new SentRequest.Form(
                read.copy(),
                asked.oldPractice(),
                hasEveryLetter(read.copy(), asked.oldPractice()),
                asked.sameAs());
    return run(
        visit.scope(),
        connection -> {
          PracticeLock.hold(connection);
          var held = links.held(connection, visit, visiting, action);
          if (held.isEmpty()) {
            return Optional.empty();
          }
          note(connection, held.get(), asked, read);
          var isShown =
              form != null
                  || read.answer() == Answer.NONE
                      && !FileVault.isKnownAsChanged(connection, asked.file());
          return Optional.of(request(connection, held.get(), asked, isShown, form));
        });
  }

  /** The copy as a PDF, which is made for this one time and kept nowhere. */
  public SentCopy copy(OpenVisit visit, String visiting) {
    var action = Action.DOWNLOAD_WHAT_WAS_SIGNED;
    var end = new SentCopy[1];
    var asked =
        run(
            visit.scope(),
            connection -> {
              var held = links.held(connection, visit, visiting, action);
              if (held.isEmpty()) {
                end[0] = new SentCopy.NotOpen();
                return null;
              }
              end[0] = nextAt(connection, held.get()).map(SentCopy.Limit::new).orElse(null);
              if (end[0] != null) {
                return null;
              }
              var form = ask(connection, held.get());
              if (form.isOnPaper()) {
                end[0] = new SentCopy.Changed();
              }
              return form;
            });
    if (end[0] != null) {
      return end[0];
    }
    var printed =
        reading.run(
            visit.caller().grant(),
            () -> {
              var read = read(asked);
              return new Printed(read, read.copy() == null ? null : print(read.copy(), asked));
            });
    return run(
        visit.scope(),
        connection -> {
          PracticeLock.hold(connection);
          var held = links.held(connection, visit, visiting, action);
          if (held.isEmpty()) {
            return new SentCopy.NotOpen();
          }
          note(connection, held.get(), asked, printed.read());
          if (printed.pdf() == null || facts(connection, held.get().request()).who() == null) {
            return new SentCopy.Changed();
          }
          var nextAt = nextAt(connection, held.get());
          if (nextAt.isPresent()) {
            return new SentCopy.Limit(nextAt.get());
          }
          history.record(
              connection, HistoryEvent.SIGNED_FORM_COPY_SAVED, Actor.VISITOR, held.get().request());
          return new SentCopy.Made(asked.reference(), printed.pdf());
        });
  }

  /**
   * The scan of a form that somebody signed on paper, as it was confirmed. It counts as a copy.
   *
   * @throws TemporarilyUnavailableException when the store doesn't answer, this link reads it
   *     already, or others of the practice read too many. Then nothing was recorded
   */
  public SentScan scan(OpenVisit visit, String visiting) {
    var action = Action.DOWNLOAD_WHAT_WAS_SIGNED;
    var end = new SentScan[1];
    var asked =
        run(
            visit.scope(),
            connection -> {
              var held = links.held(connection, visit, visiting, action);
              if (held.isEmpty()) {
                end[0] = new SentScan.NotOpen();
                return null;
              }
              end[0] = nextAt(connection, held.get()).map(SentScan.Limit::new).orElse(null);
              if (end[0] != null) {
                return null;
              }
              var file = PaperFormRows.fileOf(connection, held.get().request());
              var kept =
                  file.isEmpty() ? Optional.<KeptFile>empty() : files.find(connection, file.get());
              if (kept.isEmpty()) {
                end[0] = new SentScan.Changed();
              }
              return kept.orElse(null);
            });
    if (end[0] != null) {
      return end[0];
    }
    var content = scans.open(visit.scope(), visit.caller().grant(), asked);
    var isGiven = false;
    try {
      var result =
          run(visit.scope(), connection -> give(connection, visit, visiting, asked, content));
      isGiven = result instanceof SentScan.Opened;
      return result;
    } finally {
      if (!isGiven) {
        content.ifPresent(Content::close);
      }
    }
  }

  private SentScan give(
      Connection connection,
      OpenVisit visit,
      String visiting,
      KeptFile file,
      Optional<Content> content)
      throws SQLException {
    PracticeLock.hold(connection);
    var held = links.held(connection, visit, visiting, Action.DOWNLOAD_WHAT_WAS_SIGNED);
    if (held.isEmpty()) {
      return new SentScan.NotOpen();
    }
    var request = held.get().request();
    files.note(connection, Actor.VISITOR, request, file, content.isPresent());
    if (content.isEmpty()) {
      return new SentScan.Changed();
    }
    var nextAt = nextAt(connection, held.get());
    if (nextAt.isPresent()) {
      return new SentScan.Limit(nextAt.get());
    }
    history.record(connection, HistoryEvent.SIGNED_FORM_COPY_SAVED, Actor.VISITOR, request);
    return new SentScan.Opened(
        RequestRows.referenceOf(connection, request),
        PaperFormRows.kindOf(connection, request).orElseThrow(),
        content.get());
  }

  /** When there can be another one. Nothing when that is now. */
  private Optional<Instant> nextAt(Connection connection, Held held) throws SQLException {
    return History.nthLast(
            connection, held.request(), List.of(HistoryEvent.SIGNED_FORM_COPY_SAVED), MOST_COPIES)
        .map(first -> first.plus(DAY))
        .filter(nextAt -> nextAt.isAfter(clock.instant()));
  }

  private Asked ask(Connection connection, Held held) throws SQLException {
    var pack = RequestRows.packOf(connection, held.request()).orElseThrow();
    var entry = RequestRows.entryOnForm(connection, held.request());
    var now = RequestRows.entryOf(connection, held.request()).orElseThrow();
    var entries = Directory.entries(connection, new HashSet<>(List.of(entry, now)));
    var paper = PaperFormRows.fileOf(connection, held.request());
    if (paper.isPresent()) {
      return new Asked(
          pack,
          entry,
          facts(connection, held.request()).reference(),
          entries.get(entry).name(),
          entry.equals(now) ? null : entries.get(now).name(),
          paper.get(),
          FileVault.find(connection, paper.get()).orElseThrow(),
          true);
    }
    var kept = SignedFormRows.fileOf(connection, pack).orElse(null);
    if (kept == null && notReadable.add(pack)) {
      LOG.error("A Request was sent without a signed form");
    }
    return new Asked(
        pack,
        entry,
        facts(connection, held.request()).reference(),
        entries.get(entry).name(),
        entry.equals(now) ? null : entries.get(now).name(),
        kept,
        kept == null ? null : files.find(connection, kept).orElse(null),
        false);
  }

  private Read readIfPossible(UUID grant, Asked asked) {
    try {
      return reading.run(grant, () -> read(asked));
    } catch (TemporarilyUnavailableException _) {
      return new Read(Answer.NONE, null);
    }
  }

  /** Only with a place in {@link #reading}. */
  private Read read(Asked asked) {
    if (asked.file() == null) {
      return new Read(Answer.NOT_ASKED, null);
    }
    var content = files.read(asked.file());
    if (content.isEmpty()) {
      return new Read(Answer.CHANGED, null);
    }
    var copy = SignedFormReader.copyFor(content.get(), asked.pack(), asked.entry());
    if (copy.isEmpty() && notReadable.add(asked.pack())) {
      // The file is right, so this is our mistake, and the visitor can do nothing about it.
      LOG.errorf("No copy could be made of the signed form %s", asked.kept());
    }
    return new Read(Answer.FITS, copy.orElse(null));
  }

  private void note(Connection connection, Held held, Asked asked, Read read) throws SQLException {
    var event = HistoryEvent.SIGNED_FORM_NOT_READABLE;
    if (read.isNotReadable(asked)
        && History.nthLast(connection, held.request(), List.of(event), 1).isEmpty()) {
      history.record(connection, event, Actor.VISITOR, held.request());
    }
    if (read.answer() == Answer.FITS || read.answer() == Answer.CHANGED) {
      files.note(
          connection, Actor.VISITOR, asked.pack(), asked.file(), read.answer() == Answer.FITS);
    }
  }

  /** The page has the form also when nothing can be printed. */
  private boolean hasEveryLetter(FormCopy copy, String oldPractice) {
    return withFonts(() -> printer.hasEveryLetter(copy, oldPractice)).orElse(false);
  }

  /** Without the fonts, there is no class that uses them either. That is an Error in Java. */
  private static <T> Optional<T> withFonts(Supplier<T> work) {
    try {
      return Optional.of(work.get());
    } catch (RuntimeException | Error e) {
      LOG.errorf("The PDF of a signed form can't be made: %s", ErrorSummary.of(e));
      return Optional.empty();
    }
  }

  private byte[] print(FormCopy copy, Asked asked) {
    try {
      if (!making.tryAcquire(LONGEST_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
        throw new TemporarilyUnavailableException("Too many PDFs are waiting");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new TemporarilyUnavailableException("The wait for a PDF was interrupted");
    }
    try {
      return withFonts(() -> printer.print(copy, asked.reference(), asked.oldPractice()))
          .orElseThrow(() -> new TemporarilyUnavailableException("The PDF can't be made"));
    } finally {
      making.release();
    }
  }

  /**
   * @param isShown whether anything about the Patient may be in it
   * @param form or null
   */
  private SentRequest request(
      Connection connection, Held held, Asked asked, boolean isShown, SentRequest.Form form)
      throws SQLException {
    var facts = facts(connection, held.request());
    return new SentRequest(
        facts.reference(),
        facts.isUrgent(),
        held.practice().name(),
        held.practice().phone(),
        AnswerRows.current(connection, held.request()).orElse(null),
        RequestAnswers.possible(connection, held),
        reminders.choice(connection, held.request()).orElse(null),
        RequestEmails.isUsbRefused(connection),
        isShown && facts.who() != null
            ? new SentRequest.Shown(
                software(connection),
                facts.patient(),
                facts.who(),
                form,
                FilesAsked.open(connection, held.request()).orElse(null),
                BlockedRows.toReplace(connection, held.request(), TimeZones.zone(connection))
                    .orElse(null),
                facts.paper() == null
                    ? null
                    : new SentRequest.Paper(
                        asked.oldPractice(),
                        facts.paper().signedOn(),
                        facts.paper().kind(),
                        asked.file().size(),
                        asked.sameAs()))
            : null);
  }

  /**
   * @param paper null unless it was signed on paper
   */
  private record Facts(
      String reference, boolean isUrgent, PatientDetails patient, WhoSigns who, OnPaper paper) {}

  private record OnPaper(LocalDate signedOn, FileKind kind) {}

  /** Never the appointment, which stands beside them and is only for the practice. */
  private static Facts facts(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT r.reference, r.is_urgent, p.patient_name, p.date_of_birth, p.previous_name,
              p.patient_email, p.patient_phone, p.someone_else_signs, f.helper_name, p.id,
              o.signed_on, o.kind, o.helper_name, o.signer_name, o.signer_email, o.signer_phone,
              o.authority, o.authority_words
            FROM transfers.request r JOIN transfers.signing_pack p ON p.id = r.pack_id
            LEFT JOIN transfers.signed_form f ON f.pack_id = p.id
            LEFT JOIN transfers.paper_form o ON o.request_id = r.id WHERE r.id = ?\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        answer.next();
        var patient =
            new PatientDetails(
                answer.getString(3),
                answer.getObject(4, LocalDate.class),
                answer.getString(5),
                answer.getString(6),
                grouped(answer.getString(7)),
                answer.getBoolean(8));
        var signedOn = answer.getObject(11, LocalDate.class);
        if (signedOn != null) {
          WhoSigns who =
              patient.someoneElseSigns()
                  ? new WhoSigns.SomeoneElse(
                      answer.getString(14),
                      answer.getString(15),
                      grouped(answer.getString(16)),
                      Authority.valueOf(answer.getString(17)),
                      answer.getString(18))
                  : new WhoSigns.Patient(answer.getString(13));
          return new Facts(
              answer.getString(1),
              answer.getBoolean(2),
              patient,
              who,
              new OnPaper(signedOn, FileKind.valueOf(answer.getString(12))));
        }
        WhoSigns who =
            patient.someoneElseSigns()
                ? signer(connection, answer.getObject(10, UUID.class))
                : new WhoSigns.Patient(answer.getString(9));
        return new Facts(answer.getString(1), answer.getBoolean(2), patient, who, null);
      }
    }
  }

  /** Null when nothing says who it was. Then nothing is shown. */
  private static WhoSigns signer(Connection connection, UUID pack) throws SQLException {
    return SignerRows.of(connection, pack)
        .map(one ->
            new WhoSigns.SomeoneElse(
                one.name(), one.email(), grouped(one.phone()), one.authority(), one.words()))
        .orElse(null);
  }

  private static String grouped(String phone) {
    return phone == null ? null : FormWords.grouped(phone);
  }

  private static String software(Connection connection) throws SQLException {
    try (var question = connection.prepareStatement("SELECT software FROM core.practice");
        var answer = question.executeQuery()) {
      answer.next();
      return answer.getString(1);
    }
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, WHAT, work);
  }
}
