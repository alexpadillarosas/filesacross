package com.filesacross.transfers.requests;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.files.Compared;
import com.filesacross.core.files.RecordStore.Link;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.ReleasedFiles;
import com.filesacross.core.files.ReleasedFiles.Received;
import com.filesacross.core.files.SavedAs;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.RunningTries;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.SortedMap;
import java.util.UUID;
import java.util.stream.Stream;
import org.jboss.logging.Logger;

/**
 * Gives the people of a practice the files that it received (FR-25, AD-7). Each download is its own
 * question, and "downloaded" means that somebody got the link: nobody knows whether all of the file
 * arrived.
 *
 * <p>The store can be slow, so it is asked outside every transaction, and before anything is
 * written down. Then one transaction asks everything again under its locks and writes the History.
 * Only when that is saved does anybody get the address.
 *
 * <p>It works in every status while the practice has the file, also while the address of the Old
 * Practice is on hold: what is already here has nothing to do with that address.
 */
@ApplicationScoped
public class RecordDownloads {

  private static final Logger LOG = Logger.getLogger(RecordDownloads.class);

  /** Of an address that works for 60 seconds, so much can be over before somebody gets it. */
  static final Duration OLDEST = Duration.ofSeconds(10);

  /**
   * Nothing is written down after this. The page waits for 30 seconds: see askForFile in
   * staff-app/src/api/recordDownloads.ts. Otherwise the History would have a download of somebody
   * who was told that nothing was downloaded.
   */
  static final Duration LONGEST = Duration.ofSeconds(25);

  /** The page asks for one file after the other. */
  private final RunningTries<UUID> ofPerson = new RunningTries<>(1);

  /** So that one practice always leaves places at the store to the others: S3RecordStore has 4. */
  private final RunningTries<PracticeScope> ofPractice = new RunningTries<>(2);

  private static final Duration DAY = Duration.ofDays(1);

  /**
   * What came at one time, as the page shows it.
   *
   * @param id of the Delivery
   * @param senderName as somebody of the Old Practice typed it
   * @param round which sending it was. The History says it, too
   * @param kind null when only a later release knows it
   * @param isForMore whether it came after somebody asked for more files. Then the kind is about
   *     what was asked for, and not about the whole Record
   * @param leftOut as in {@link OpenedRequest.Received}
   * @param deletedOn the day on which its files are deleted that nobody confirmed until then
   */
  public record Round(
      UUID id,
      int round,
      Instant at,
      String senderName,
      DeliveryKind kind,
      boolean isForMore,
      SortedMap<RefusedWhy, Integer> leftOut,
      LocalDate deletedOn,
      List<Shown> files) {

    /** Never the name, because this can get into a log. */
    @Override
    public String toString() {
      return "Round " + at;
    }
  }

  /**
   * One file of it.
   *
   * @param name as its sender wrote it. It can name the Patient
   * @param savedAs what it is called on the computer of whoever downloads it
   * @param compared only a hint: whether the name and the date of birth of the Patient were found.
   *     Null when this release doesn't know what it says
   * @param isBlocked whether a virus was found in it after it was received. Then nobody gets it
   * @param firstDownloadedAt or null
   */
  public record Shown(
      UUID id,
      String name,
      long size,
      int number,
      String savedAs,
      Compared compared,
      boolean isBlocked,
      Instant firstDownloadedAt) {

    /** Never the name, because this can get into a log. */
    @Override
    public String toString() {
      return "Shown " + id;
    }
  }

  private final Transactions transactions;
  private final ReleasedFiles files;
  private final History history;
  private final Clock clock;

  public RecordDownloads(
      Transactions transactions, ReleasedFiles files, History history, Clock clock) {
    this.transactions = transactions;
    this.files = files;
    this.history = history;
    this.clock = clock;
  }

  /**
   * Everything that the practice still has for a Request, the newest first. Only for whoever may
   * download it, because already the name of a file can say a lot. Whoever may open a Request may
   * that, too.
   */
  static List<Round> rounds(Connection connection, UUID request, Instant now) throws SQLException {
    var askedAfter = FilesAsked.firstAfter(connection, request);
    var found = new ArrayList<Round>();
    var reference = RequestRows.referenceOf(connection, request);
    for (var round : ReleaseRows.rounds(connection, request)) {
      var shown =
          ReleasedFiles.received(connection, round.delivery()).stream()
              .map(file ->
                  new Shown(
                      file.id(),
                      file.name(),
                      file.size(),
                      file.number(),
                      savedAs(reference, round, file).name(),
                      file.compared(),
                      file.isBlocked(),
                      file.firstDownloadedAt()))
              .toList();
      var end = RecordEnd.of(connection, round.delivery(), now);
      // In between, somebody can have confirmed them.
      if (!shown.isEmpty() && end.isPresent()) {
        found.add(
            new Round(
                round.delivery(),
                round.round(),
                round.at(),
                round.senderName(),
                round.kind(),
                askedAfter.isPresent() && round.round() > askedAfter.getAsInt(),
                Requests.countOf(round.leftOut()),
                end.get().day(connection),
                shown));
      }
    }
    return found;
  }

  private static SavedAs savedAs(String reference, ReleaseRows.Round round, Received file) {
    return SavedAs.of(reference, round.round(), file.number(), file.name());
  }

  /** One file with what its name for saving needs. */
  private record Found(Received file, ReleaseRows.Round round, SavedAs savedAs) {}

  /** Either the file, or why nobody gets it. */
  private record Asked(Found found, DownloadResult instead) {}

  /**
   * One link to one file. Each time counts, and is written down.
   *
   * @throws TemporarilyUnavailableException when the store doesn't answer or has no such file, when
   *     all of it takes too long, or when one too many is asked for at the same moment. Then
   *     nothing was written down, and nobody has an address
   */
  public DownloadResult download(PracticeScope scope, SignedIn who, UUID request, UUID file) {
    return ofPerson.run(
        who.person(), () -> ofPractice.run(scope, () -> downloadOne(scope, who, request, file)));
  }

  private DownloadResult downloadOne(PracticeScope scope, SignedIn who, UUID request, UUID file) {
    var end = clock.instant().plus(LONGEST);
    var asked =
        run(
            scope,
            connection -> {
              var found = find(connection, request, file, false);
              // Before the store is asked for nothing. What counts is asked again below.
              var wait = waitUntil(connection, request, who);
              PracticeLock.check(connection, clock, who, Action.DOWNLOAD_RECORD);
              if (found.isEmpty()) {
                return new Asked(null, new DownloadResult.NotFound());
              }
              return new Asked(found.get(), wait.map(DownloadResult.Limit::new).orElse(null));
            });
    if (asked.instead() != null) {
      return asked.instead();
    }
    var link = link(asked.found());
    if (link.isEmpty()) {
      return missing(scope, request, asked.found());
    }
    // Its time began when the store's answer was ready, which is just before this.
    var tooLate = earlier(end, clock.instant().plus(OLDEST));
    return run(
        scope,
        connection -> {
          // The Directory entry isn't held: nothing of it is read here or changed, and what is here
          // already has nothing to do with its address.
          PracticeLock.hold(connection, clock, who, Action.DOWNLOAD_RECORD);
          var pack = RequestRows.packOf(connection, request);
          if (pack.isEmpty()) {
            return new DownloadResult.NotFound();
          }
          // In the order of every other change. Whoever deletes the form with its Requests holds
          // it as well, and so waits for the entry.
          PackRows.hold(connection, pack.get());
          RequestLifecycle.hold(connection, request);
          return give(connection, who, request, asked.found(), link.get(), tooLate);
        });
  }

  private static Instant earlier(Instant one, Instant other) {
    return one.isBefore(other) ? one : other;
  }

  /** Outside a transaction. */
  private Optional<Link> link(Found found) {
    try {
      return files.link(found.file(), found.savedAs());
    } catch (TemporarilyUnavailableException e) {
      LOG.errorf("No address for the file %s: %s", found.file().id(), ErrorSummary.of(e));
      throw e;
    }
  }

  /** The store has none. That is right only when it was deleted in this moment. */
  private DownloadResult missing(PracticeScope scope, UUID request, Found asked) {
    var id = asked.file().id();
    if (run(scope, connection -> find(connection, request, id, false)).isEmpty()) {
      return new DownloadResult.NotFound();
    }
    LOG.errorf("The file %s was received, and it isn't in its store", id);
    throw new TemporarilyUnavailableException("A received file isn't in its store");
  }

  /** Always from the Request on, so the ID of a file alone opens nothing. */
  private static Optional<Found> find(
      Connection connection, UUID request, UUID file, boolean isHeld) throws SQLException {
    var rounds =
        isHeld
            ? ReleaseRows.holdRounds(connection, request)
            : ReleaseRows.rounds(connection, request);
    if (rounds.isEmpty()) {
      return Optional.empty();
    }
    var reference = RequestRows.referenceOf(connection, request);
    for (var round : rounds) {
      var found =
          isHeld
              ? ReleasedFiles.hold(connection, round.delivery(), file)
              : ReleasedFiles.received(connection, round.delivery(), file);
      if (found.isPresent()) {
        // Nobody gets a file with a virus that was found late (D-124), and Staff read why.
        return found
            .filter(received -> !received.isBlocked())
            .map(received -> new Found(received, round, savedAs(reference, round, received)));
      }
    }
    return Optional.empty();
  }

  private DownloadResult give(
      Connection connection, SignedIn who, UUID request, Found before, Link link, Instant tooLate)
      throws SQLException {
    var found = find(connection, request, before.file().id(), true);
    if (found.isEmpty()) {
      return new DownloadResult.NotFound();
    }
    var wait = waitUntil(connection, request, who);
    if (wait.isPresent()) {
      return new DownloadResult.Limit(wait.get());
    }
    // After everything that can wait for somebody else, and before anything is written down.
    if (!clock.instant().isBefore(tooLate)) {
      throw new TemporarilyUnavailableException("Giving out a received file took too long");
    }
    var file = found.get().file();
    history.record(
        connection,
        HistoryEvent.FILE_DOWNLOADED,
        Actor.person(who.person()),
        request,
        Detail.of(Detail.Name.NUMBER, file.number()),
        Detail.of(Detail.Name.ROUND, found.get().round().round()),
        Detail.file(file.id()));
    return new DownloadResult.Given(
        link.address(), ReleasedFiles.noteDownload(connection, file, clock.instant()));
  }

  /**
   * When this person can download files of this Request again, or nothing when that is now. It is
   * exact only while the Request is held.
   */
  private Optional<Instant> waitUntil(Connection connection, UUID request, SignedIn who)
      throws SQLException {
    var limit = SettingValues.count(connection, Setting.DOWNLOADS_PER_DAY);
    var event = HistoryEvent.FILE_DOWNLOADED;
    // So that the colleagues of somebody who used up their part still get the files.
    var ofOne = History.nthLast(connection, request, event, who.person(), limit / 2);
    return Stream.concat(
            ofOne.stream(), History.nthLast(connection, request, List.of(event), limit).stream())
        .max(Comparator.naturalOrder())
        .map(last -> last.plus(DAY))
        .filter(clock.instant()::isBefore);
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, "Downloading a received file", work);
  }
}
