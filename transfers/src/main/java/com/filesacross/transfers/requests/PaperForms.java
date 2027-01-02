package com.filesacross.transfers.requests;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.files.FileVault;
import com.filesacross.core.files.FileVault.KeptFile;
import com.filesacross.core.files.FileVault.NewCopy;
import com.filesacross.core.files.ScanStore.Content;
import com.filesacross.core.files.ScanStore.Sum;
import com.filesacross.core.files.Scans;
import com.filesacross.core.files.Scans.Cleared;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.RunningTries;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.transfers.requests.PaperConfirmResult.WhyVersion;
import com.filesacross.transfers.requests.PaperFormRows.Print;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Forms that somebody signs on paper (FR-8, FR-9): one for each Old Practice, which names only that
 * one. Staff say that the scan of it can be read, is signed and is the right one, and only then it
 * is the Signed Form of its Request (G-25). Nobody here checks who signed.
 */
@ApplicationScoped
public class PaperForms {

  /** For the log. */
  private static final String WHAT = "A form on paper";

  /** Whoever loads the page again so soon goes on with the same printing. */
  private static final Duration SAME_PRINTING = Duration.ofMinutes(10);

  /** For each Request, so that nobody copies the same scan twice at once. */
  private final RunningTries<UUID> confirming = new RunningTries<>(1);

  private final Transactions transactions;
  private final Scans scans;
  private final FileVault files;
  private final StoredForms stored;
  private final RequestLifecycle lifecycle;
  private final History history;
  private final Clock clock;

  public PaperForms(
      Transactions transactions,
      Scans scans,
      FileVault files,
      RequestLifecycle lifecycle,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.scans = scans;
    this.files = files;
    this.stored = new StoredForms(files, history);
    this.lifecycle = lifecycle;
    this.history = history;
    this.clock = clock;
  }

  /**
   * Everything that the paper says. Whoever prints the same again gets the same version, so both
   * papers count. It says everything about the Patient, so each time counts as an opening of the
   * Request.
   */
  public PaperPrintResult print(PracticeScope scope, SignedIn who, UUID request) {
    return run(
        scope,
        connection -> {
          PracticeLock.hold(connection, clock, who, Action.PRINT_FORM);
          var held = hold(connection, request);
          if (held.isEmpty()) {
            return new PaperPrintResult.NotFound();
          }
          var pack = held.get();
          var one = pack.request(request);
          if (!one.isWaiting()) {
            return new PaperPrintResult.NotWaiting();
          }
          if (pack.rejected().isPresent()) {
            return new PaperPrintResult.Rejected(pack.isFrozen());
          }
          if (pack.twice().isPresent()) {
            return new PaperPrintResult.SameTwice(pack.isFrozen());
          }
          RequestRows.hold(connection, request);
          var wait = OpeningRows.record(connection, clock, who, List.of(request), null);
          if (wait.isPresent()) {
            return new PaperPrintResult.Limit(wait.get());
          }
          var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
          var text = textOf(connection, pack, one, TimeZones.today(connection, now));
          var fingerprint = text.fingerprint();
          var newest = PaperFormRows.newest(connection, request);
          var print =
              newest
                  .filter(before -> before.fingerprint().equals(fingerprint))
                  .orElseGet(() ->
                      new Print(
                          Ids.next(now),
                          newest.map(Print::number).orElse(0) + 1,
                          fingerprint,
                          now));
          if (newest.isEmpty() || newest.get() != print) {
            PaperFormRows.addPrint(
                connection, request, print, text.entry(), text.words(), who.person());
          }
          if (!hasJustPrinted(connection, who, request, print, now)) {
            history.record(
                connection,
                HistoryEvent.FORM_PRINTED,
                Actor.person(who.person()),
                request,
                Detail.of(Detail.Name.NUMBER, print.number()));
          }
          var waiting =
              pack.requests().stream()
                  .filter(SigningPack.Request::isWaiting)
                  .map(SigningPack.Request::id)
                  .toList();
          var place = waiting.indexOf(request) + 1;
          return new PaperPrintResult.Printed(
              one.reference(),
              print.number(),
              one.oldPractice(),
              text,
              place,
              waiting.size(),
              place < waiting.size() ? waiting.get(place) : null);
        });
  }

  private static boolean hasJustPrinted(
      Connection connection, SignedIn who, UUID request, Print print, Instant now)
      throws SQLException {
    return History.last(
            connection, HistoryEvent.FORM_PRINTED, request, who.person(), print.number())
        .filter(last -> last.plus(SAME_PRINTING).isAfter(now))
        .isPresent();
  }

  /**
   * @param day of the signature, which decides whether the Patient is under 18
   */
  private static PaperText textOf(
      Connection connection, SigningPack pack, SigningPack.Request one, LocalDate day)
      throws SQLException {
    return textOf(connection, pack, one, Age.isUnder18(pack.patient().dateOfBirth(), day));
  }

  private static PaperText textOf(
      Connection connection, SigningPack pack, SigningPack.Request one, boolean isUnder18)
      throws SQLException {
    // The gate lets nobody in here before a practice was checked. What was confirmed once stays so.
    var practice = Identities.standing(connection).lastChecked().identity();
    return PaperWords.with(
        pack.patient(),
        practice.name(),
        practice.phone(),
        NamedPractice.of(one.oldPractice()),
        isUnder18);
  }

  /** Its pack, which nobody else changes until the transaction ends. */
  private static Optional<SigningPack> hold(Connection connection, UUID request)
      throws SQLException {
    var pack = RequestRows.packOf(connection, request);
    if (pack.isEmpty()) {
      return Optional.empty();
    }
    PackRows.hold(connection, pack.get());
    return PackRows.read(connection, pack.get());
  }

  /**
   * One of the two, or why there is none.
   *
   * @param kept what was confirmed
   * @param scan what waits for that
   */
  private record Found(KeptFile kept, Cleared scan, PaperLookResult instead) {}

  /**
   * The scan, or the form that was made of it. It can say everything about the Patient, so each
   * time counts as an opening of the Request.
   *
   * @throws TemporarilyUnavailableException when the store doesn't answer, this person reads
   *     another one, or others of the practice read too many. Then nothing was recorded
   */
  public PaperLookResult look(PracticeScope scope, SignedIn who, UUID request) {
    var asked =
        run(
            scope,
            connection -> {
              var found = find(connection, who, request);
              PracticeLock.check(connection, clock, who, Action.SEE_REQUEST);
              return found;
            });
    if (asked.instead() != null) {
      return asked.instead();
    }
    var content =
        asked.kept() == null
            ? scans.open(scope, who.person(), asked.scan())
            : scans.open(scope, who.person(), asked.kept());
    var isGiven = false;
    try {
      var result =
          run(
              scope,
              connection -> {
                var opened = note(connection, who, request, asked, content);
                // Whoever was removed meanwhile gets nothing, and nothing is recorded.
                PracticeLock.check(connection, clock, who, Action.SEE_REQUEST);
                return opened;
              });
      isGiven = result instanceof PaperLookResult.Opened;
      return result;
    } finally {
      if (!isGiven) {
        content.ifPresent(Content::close);
      }
    }
  }

  private Found find(Connection connection, SignedIn who, UUID request) throws SQLException {
    var file = PaperFormRows.fileOf(connection, request);
    var scan =
        file.isPresent()
            ? Optional.<Cleared>empty()
            : Scans.cleared(connection, request, clock.instant());
    if (file.isEmpty() && scan.isEmpty()) {
      return new Found(null, null, new PaperLookResult.NotFound());
    }
    // Before the store is asked for nothing. What counts is asked again below.
    var wait = OpeningRows.waitUntil(connection, clock, who, 1);
    if (wait.isPresent()) {
      return new Found(null, null, new PaperLookResult.Limit(wait.get()));
    }
    if (file.isEmpty()) {
      return new Found(null, scan.get(), null);
    }
    return stored
        .find(connection, file.get())
        .map(kept -> new Found(kept, null, null))
        .orElseGet(() -> new Found(null, null, new PaperLookResult.Changed()));
  }

  private PaperLookResult note(
      Connection connection, SignedIn who, UUID request, Found asked, Optional<Content> content)
      throws SQLException {
    if (RequestRows.hold(connection, request).isEmpty()) {
      return new PaperLookResult.NotFound();
    }
    var person = Actor.person(who.person());
    if (asked.kept() != null) {
      stored.note(connection, person, request, asked.kept(), content.isPresent());
      if (content.isEmpty()) {
        return new PaperLookResult.Changed();
      }
    } else if (content.isEmpty()
        || !Optional.of(asked.scan()).equals(Scans.cleared(connection, request, clock.instant()))) {
      // It was confirmed, replaced or deleted meanwhile.
      return new PaperLookResult.NotFound();
    }
    var wait = OpeningRows.record(connection, clock, who, List.of(request), null);
    if (wait.isPresent()) {
      return new PaperLookResult.Limit(wait.get());
    }
    if (asked.kept() != null) {
      history.record(connection, HistoryEvent.SIGNED_FORM_OPENED, person, request);
    } else {
      history.record(
          connection,
          HistoryEvent.PAPER_FORM_OPENED,
          person,
          request,
          Detail.file(asked.scan().id()));
    }
    return new PaperLookResult.Opened(
        RequestRows.referenceOf(connection, request),
        asked.kept() == null
            ? asked.scan().kind()
            : PaperFormRows.kindOf(connection, request).orElseThrow(),
        content.get());
  }

  /**
   * What somebody typed from the paper, and says about it.
   *
   * @param file the scan that the page showed
   * @param version that stands on the paper, or null
   * @param signedOn the day beside the signature, as typed
   */
  public record Typed(
      UUID file,
      Integer version,
      String signedOn,
      WhoSigns.Typed who,
      boolean isReadable,
      boolean isSigned,
      boolean isRightForm) {

    /** Never what was typed, because this can get into a log. */
    @Override
    public String toString() {
      return "What was typed about " + file;
    }
  }

  /**
   * Makes the scan the Signed Form of its Request, and of no other one. It is copied first, and
   * outside of any transaction, because the store can be slow. Only then one transaction asks
   * everything again, and says that it is the Signed Form, together with everything that follows
   * from it. When that doesn't happen, nobody signed anything, the scan stays, and the clean-up
   * removes the copy.
   *
   * @throws TemporarilyUnavailableException when it couldn't be copied. Then nothing was confirmed,
   *     and it can be tried again
   */
  public PaperConfirmResult confirm(PracticeScope scope, SignedIn who, UUID request, Typed typed) {
    return confirming.run(request, () -> confirmOne(scope, who, request, typed));
  }

  private PaperConfirmResult confirmOne(
      PracticeScope scope, SignedIn who, UUID request, Typed typed) {
    var asked = run(scope, connection -> compare(connection, who, request, typed));
    if (asked.instead() != null) {
      return asked.instead();
    }
    var sum = scans.sum(asked.scan());
    if (sum.isEmpty()) {
      // The checks saw another one. The store is the only one that could do that.
      throw new TemporarilyUnavailableException("A scan isn't where it arrived");
    }
    var copy = begin(scope, who, request, sum.get());
    scans.store(asked.scan(), copy, sum.get());
    return run(
        scope,
        connection -> {
          var again = compare(connection, who, request, typed);
          return again.instead() == null
              ? finish(connection, who, request, again, copy)
              : again.instead();
        });
  }

  /** The row comes before the file. */
  private NewCopy begin(PracticeScope scope, SignedIn who, UUID request, Sum sum) {
    return run(
            scope,
            connection -> {
              PracticeLock.hold(connection, clock, who, Action.ATTACH_PAPER_FORM);
              // The limit is exact only when nobody else begins one.
              hold(connection, request);
              return scans.begin(connection, request, sum);
            })
        .orElseThrow(
            () -> new TemporarilyUnavailableException("Too many copies of one scan were begun"));
  }

  /**
   * @param instead why it can't be confirmed like this, or null. Then all the others are there
   */
  private record Ready(
      UUID pack,
      Cleared scan,
      UUID print,
      LocalDate signedOn,
      WhoSigns signer,
      PaperConfirmResult instead) {

    private static Ready not(PaperConfirmResult instead) {
      return new Ready(null, null, null, null, null, instead);
    }
  }

  /**
   * The practice, the pack and the scan are held afterwards, so that all of it stays true. The
   * Directory entry isn't held, as for a signature on a screen. FilesAcross can decide about it at
   * this moment, and that is the same as a decision just afterwards: {@link SendingConditions} ask
   * for the entry again before anything is sent, and {@link EntryMoves} holds the practice, too.
   */
  private Ready compare(Connection connection, SignedIn who, UUID request, Typed typed)
      throws SQLException {
    PracticeLock.hold(connection, clock, who, Action.ATTACH_PAPER_FORM);
    var held = hold(connection, request);
    if (held.isEmpty()) {
      return Ready.not(new PaperConfirmResult.NotFound());
    }
    var pack = held.get();
    var one = pack.request(request);
    var day = TypedDate.of(typed.signedOn());
    var checked = WhoSigns.check(connection, typed.who());
    if (one.paper() != null) {
      // The same press again, whose first answer was lost.
      var isSame =
          History.has(
                  connection,
                  HistoryEvent.PAPER_FORM_CONFIRMED,
                  request,
                  who.person(),
                  typed.file())
              && Integer.valueOf(one.paper().version()).equals(typed.version())
              && day.equals(Optional.of(one.paper().signedOn()))
              && one.paper().who().equals(checked.who());
      return Ready.not(
          isSame ? new PaperConfirmResult.Confirmed() : new PaperConfirmResult.Closed());
    }
    if (!one.isWaiting()) {
      return Ready.not(
          pack.isSigned() && !one.isFinished()
              ? new PaperConfirmResult.SignedOnScreen()
              : new PaperConfirmResult.Closed());
    }
    if (pack.rejected().isPresent()) {
      return Ready.not(new PaperConfirmResult.Rejected());
    }
    if (pack.twice().isPresent()) {
      return Ready.not(new PaperConfirmResult.SameTwice());
    }
    if ((typed.who().signer() != null) != pack.patient().someoneElseSigns()) {
      // The page asked for the other one, so the details were corrected meanwhile.
      return Ready.not(new PaperConfirmResult.Closed());
    }
    lifecycle.holdWaiting(connection, pack.id());
    var scan = Scans.cleared(connection, request, clock.instant());
    if (scan.isEmpty() || !scan.get().id().equals(typed.file())) {
      return Ready.not(new PaperConfirmResult.FilesChanged());
    }
    var newest = PaperFormRows.newest(connection, request);
    var wrong = wrong(connection, who, request, typed, day, newest);
    if (!wrong.isEmpty() || !checked.wrong().isEmpty()) {
      return Ready.not(new PaperConfirmResult.Wrong(wrong, checked.wrong()));
    }
    var version = wrongVersion(connection, pack, one, typed.version(), day.orElseThrow(), newest);
    if (version.isPresent()) {
      return Ready.not(version.get());
    }
    return new Ready(pack.id(), scan.get(), newest.get().id(), day.get(), checked.who(), null);
  }

  /**
   * Nothing when the paper is the last one that was printed, and still says what is true. A number
   * that none of ours has was mistyped, and nobody must sign again for that.
   */
  private static Optional<PaperConfirmResult> wrongVersion(
      Connection connection,
      SigningPack pack,
      SigningPack.Request one,
      int typed,
      LocalDate day,
      Optional<Print> newest)
      throws SQLException {
    if (newest.isEmpty() || typed < 1 || typed > newest.get().number()) {
      return Optional.of(new PaperConfirmResult.WrongVersion(WhyVersion.UNKNOWN, null));
    }
    var isUnder18 = Age.isUnder18(pack.patient().dateOfBirth(), day);
    var printed = newest.get().fingerprint();
    if (!textOf(connection, pack, one, isUnder18).fingerprint().equals(printed)) {
      // It says something else from the 18th birthday on, and what counts is the day of signing.
      var isGrownUp =
          !isUnder18
              && typed == newest.get().number()
              && textOf(connection, pack, one, true).fingerprint().equals(printed);
      return Optional.of(
          new PaperConfirmResult.WrongVersion(
              isGrownUp ? WhyVersion.GROWN_UP : WhyVersion.DETAILS_CHANGED, null));
    }
    return typed == newest.get().number()
        ? Optional.empty()
        : Optional.of(new PaperConfirmResult.WrongVersion(WhyVersion.OLDER, newest.get().number()));
  }

  private Set<WrongPaper> wrong(
      Connection connection,
      SignedIn who,
      UUID request,
      Typed typed,
      Optional<LocalDate> day,
      Optional<Print> newest)
      throws SQLException {
    var wrong = EnumSet.noneOf(WrongPaper.class);
    if (!History.has(
        connection, HistoryEvent.PAPER_FORM_OPENED, request, who.person(), typed.file())) {
      wrong.add(WrongPaper.NOT_LOOKED_AT);
    }
    if (typed.version() == null) {
      wrong.add(WrongPaper.VERSION_MISSING);
    }
    if (day.isEmpty()) {
      wrong.add(WrongPaper.DATE_WRONG);
    } else {
      wrongDay(connection, day.get(), typed.version(), newest).ifPresent(wrong::add);
    }
    if (!typed.isReadable()) {
      wrong.add(WrongPaper.NOT_READABLE);
    }
    if (!typed.isSigned()) {
      wrong.add(WrongPaper.NOT_SIGNED);
    }
    if (!typed.isRightForm()) {
      wrong.add(WrongPaper.NOT_THE_RIGHT_FORM);
    }
    return wrong;
  }

  /** All days are those of the practice. */
  private Optional<WrongPaper> wrongDay(
      Connection connection, LocalDate day, Integer version, Optional<Print> newest)
      throws SQLException {
    var now = clock.instant();
    var zone = java.time.ZoneId.of("Australia/Sydney");
    if (day.isAfter(LocalDate.ofInstant(now, zone))) {
      return Optional.of(WrongPaper.DATE_IN_FUTURE);
    }
    // Of an older version, its number is what is wrong.
    if (newest.isPresent()
        && Integer.valueOf(newest.get().number()).equals(version)
        && day.isBefore(LocalDate.ofInstant(newest.get().firstAt(), zone))) {
      return Optional.of(WrongPaper.DATE_BEFORE_PRINT);
    }
    var sendBy =
        TimeZones.after(
            zone,
            day.atStartOfDay(zone).toInstant(),
            SettingValues.period(connection, Setting.REQUEST_TO_SEND));
    return now.isBefore(sendBy) ? Optional.empty() : Optional.of(WrongPaper.DATE_TOO_OLD);
  }

  /** The practice, the pack, its waiting Requests and the scan are held. */
  private PaperConfirmResult finish(
      Connection connection, SignedIn who, UUID request, Ready ready, NewCopy copy)
      throws SQLException {
    if (!files.keep(connection, copy)) {
      // Everything is undone.
      throw new TemporarilyUnavailableException("A form on paper came too late to be kept");
    }
    var person = Actor.person(who.person());
    history.record(
        connection,
        HistoryEvent.PAPER_FORM_CONFIRMED,
        person,
        request,
        Detail.of(
            Detail.Name.NUMBER, PaperFormRows.newest(connection, request).orElseThrow().number()),
        Detail.file(ready.scan().id()));
    lifecycle.signOnPaper(
        connection,
        person,
        ready.pack(),
        request,
        new PaperFormRows.Confirmed(
            ready.print(),
            copy.id(),
            ready.scan().kind(),
            ready.signedOn(),
            ready.signer(),
            who.person(),
            clock.instant().truncatedTo(ChronoUnit.MICROS)));
    Scans.noteKept(connection, ready.scan(), clock.instant());
    return new PaperConfirmResult.Confirmed();
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, WHAT, work);
  }
}
