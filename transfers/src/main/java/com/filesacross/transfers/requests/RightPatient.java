package com.filesacross.transfers.requests;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.files.FileVault.NewFile;
import com.filesacross.core.files.ReleasedFiles;
import com.filesacross.core.files.ReleasedFiles.Held;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.outside.OutsideEntry;
import com.filesacross.core.outside.OutsideLog;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jboss.logging.Logger;

/**
 * Somebody of the practice confirms that all files of a Request belong to the right Patient, and
 * then every copy is deleted (FR-26, AD-7). That can't be undone, so nothing is believed that the
 * page says: it names the files that it showed, and they must be exactly what the practice has.
 *
 * <ol>
 *   <li>One transaction asks whether this may be, and writes the receipt.
 *   <li>The receipt is stored, outside every transaction.
 *   <li>One transaction asks everything again and does all of it or nothing: it gives up the files,
 *       ends the Request, and adds the History, the entry outside the database, the receipt and its
 *       emails.
 * </ol>
 *
 * <p>From the end of that one on, nobody can start a new download. An address that was given out
 * just before works for a minute at most, or until the file is gone. Then {@link
 * com.filesacross.core.files.RemovalWork} deletes the copies, also after a stop, and tries until
 * none is left.
 *
 * <p>A file with a virus that was found late can't be downloaded, so it doesn't hold this up. It
 * isn't counted as confirmed, and is deleted with the others.
 *
 * <p>It works only at Received. Whether also while more files are awaited is open (D-28).
 */
@ApplicationScoped
public class RightPatient {
  private static volatile boolean trial;


  private static final Logger LOG = Logger.getLogger(RightPatient.class);

  private static final String WHAT = "Confirming the right Patient";

  /**
   * Nothing is confirmed after this. The page waits for 30 seconds: see confirmRightPatient in
   * staff-app/src/api/rightPatient.ts. Otherwise files could go of which somebody was told that
   * nothing happened.
   */
  static final Duration LONGEST = Duration.ofSeconds(25);

  private final Transactions transactions;
  private final RequestLifecycle lifecycle;
  private final DeliveryReceipts receipts;
  private final DeletionWarnings warnings;
  private final History history;
  private final OutsideLog log;
  private final Clock clock;

  public RightPatient(
      Transactions transactions,
      RequestLifecycle lifecycle,
      DeliveryReceipts receipts,
      DeletionWarnings warnings,
      History history,
      OutsideLog log,
      Clock clock) {
    this.transactions = transactions;
    this.lifecycle = lifecycle;
    this.receipts = receipts;
    this.warnings = warnings;
    this.history = history;
    this.log = log;
    this.clock = clock;
  }

  /**
   * What the page showed when the person confirmed.
   *
   * @param newest the newest Delivery of which it showed a file
   * @param files every file, also a blocked one
   * @param blocked those of them that it showed as blocked
   * @param endsAdditions when those were sent that it said are being checked and will be deleted,
   *     or null without such a warning
   */
  public record Shown(UUID newest, Set<UUID> files, Set<UUID> blocked, Instant endsAdditions) {}

  /**
   * @param instead why nothing can be confirmed, or null
   * @param held every file, in the order of the IDs
   */
  private record Asked(
      RightPatientResult instead, List<ReleaseRows.Round> rounds, List<Held> held) {

    private static Asked no(RightPatientResult why) {
      return new Asked(why, List.of(), List.of());
    }

    /**
     * Nobody says anything about a blocked one. Somebody can have opened it before the virus was
     * found, but nobody can any more.
     */
    private DeliveryReceipts.Count count() {
      var blocked = (int) held.stream().filter(Held::isBlocked).count();
      return new DeliveryReceipts.Count(held.size() - blocked, blocked);
    }
  }

  private record Prepared(RightPatientResult instead, Receipts.Written receipt, NewFile file) {}

  /**
   * @throws TemporarilyUnavailableException when the receipt can't be stored, or it takes too long.
   *     Then nothing was confirmed and nothing is deleted
   */
  public RightPatientResult confirm(PracticeScope scope, SignedIn who, UUID request, Shown shown) {
    var at = clock.instant();
    // Once more when something that the receipt says changed meanwhile, such as a name.
    for (var tries = 0; tries < 2; tries++) {
      trial = false;
      var prepared = run(scope, connection -> prepare(connection, who, request, shown, at));
      if (prepared.instead() != null) {
        return prepared.instead();
      }
      receipts.store(prepared.file());
      trial = true;
      var result = run(scope, connection -> finish(connection, who, request, shown, at, prepared));
      if (result != null) {
        return result;
      }
    }
    throw new TemporarilyUnavailableException("The words of a receipt changed twice");
  }

  /** Everything that it depends on stays as it is found here until the transaction ends. */
  private Asked ask(Connection connection, SignedIn who, UUID request, Shown shown)
      throws SQLException {
    PracticeLock.hold(connection, clock, who, Action.CONFIRM_FILES);
    var pack = RequestRows.packOf(connection, request);
    if (pack.isEmpty()) {
      return Asked.no(new RightPatientResult.NotFound());
    }
    PackRows.hold(connection, pack.get());
    var status = RequestLifecycle.hold(connection, request).status();
    // Again, because the answer was lost, or a colleague did the same. This comes before the
    // status, because somebody can have asked for more files since. Only a confirmation makes a
    // receipt of this kind. It names the newest round of that time, so no later one is meant.
    if (DeliveryReceipts.newest(connection, request).filter(shown.newest()::equals).isPresent()) {
      return Asked.no(new RightPatientResult.Done());
    }
    if (status != Status.RECEIVED) {
      return Asked.no(new RightPatientResult.RequestChanged());
    }
    var rounds = ReleaseRows.holdRounds(connection, request);
    var held =
        ReleasedFiles.holdAll(
            connection, rounds.stream().map(ReleaseRows.Round::delivery).toList());
    var with = rounds.stream().filter(round -> isOf(round, held)).toList();
    var found = new Asked(null, with, held);
    if (found.count().confirmed() == 0
        || !with.getFirst().delivery().equals(shown.newest())
        || held.size() != shown.files().size()
        || !held.stream().map(Held::id).allMatch(shown.files()::contains)
        // A virus that was found since then changes what somebody says with a "yes".
        || !held.stream()
            .filter(Held::isBlocked)
            .map(Held::id)
            .collect(Collectors.toSet())
            .equals(shown.blocked())) {
      return Asked.no(new RightPatientResult.FilesChanged());
    }
    var missing =
        held.stream()
            .filter(file -> !file.isBlocked() && !file.wasDownloaded())
            .map(Held::id)
            .toList();
    if (!missing.isEmpty()) {
      return Asked.no(new RightPatientResult.NotDownloaded(missing));
    }
    return !trial && MissingFiles.needsWarning(connection, request, shown.endsAdditions())
        ? Asked.no(new RightPatientResult.AdditionsRunning())
        : found;
  }

  private static boolean isOf(ReleaseRows.Round round, List<Held> held) {
    return held.stream().anyMatch(file -> file.subject().equals(round.delivery()));
  }

  private Prepared prepare(
      Connection connection, SignedIn who, UUID request, Shown shown, Instant at)
      throws SQLException {
    var asked = ask(connection, who, request, shown);
    if (asked.instead() != null) {
      return new Prepared(asked.instead(), null, null);
    }
    var receipt = receipts.write(connection, request, asked.count(), at);
    return new Prepared(null, receipt, receipts.begin(connection, shown.newest(), receipt));
  }

  /** Null when the receipt says something that isn't so any more. */
  private RightPatientResult finish(
      Connection connection, SignedIn who, UUID request, Shown shown, Instant at, Prepared prepared)
      throws SQLException {
    var asked = ask(connection, who, request, shown);
    if (asked.instead() != null) {
      return asked.instead();
    }
    if (!receipts.write(connection, request, asked.count(), at).equals(prepared.receipt())) {
      return null;
    }
    // After everything that can wait for somebody else, and before anything is given up.
    if (!clock.instant().isBefore(at.plus(LONGEST))) {
      throw new TemporarilyUnavailableException("Confirming the right Patient took too long");
    }
    var actor = Actor.person(who.person());
    // First the files, as in every other change: what follows holds the link.
    ReleasedFiles.remove(connection, asked.held(), at);
    for (var round : asked.rounds()) {
      warnings.removeWaiting(connection, round.delivery());
      log.add(connection, OutsideEntry.Kind.FILES_CONFIRMED, round.delivery());
    }
    history.recordAt(
        connection,
        at,
        HistoryEvent.RECEIVED_FILES_CONFIRMED,
        actor,
        request,
        Detail.of(Detail.Name.FILES, asked.count().confirmed()),
        Detail.of(Detail.Name.NUMBER, asked.count().blocked()));
    // This also ends a link for a missing file, and everything that was added and isn't released.
    lifecycle.change(connection, actor, request, Status.COMPLETE, null);
    receipts.give(
        connection,
        request,
        shown.newest(),
        prepared.receipt(),
        prepared.file(),
        asked.count(),
        at);
    LOG.infof("%d files of the Request %s were confirmed", asked.count().confirmed(), request);
    return new RightPatientResult.Done();
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, WHAT, work);
  }
}
