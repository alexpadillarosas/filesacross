package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.access.UploadLinks.Link;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.files.AddedFile;
import com.filesacross.core.files.IncomingFiles;
import com.filesacross.core.files.IncomingFiles.Arrived;
import com.filesacross.core.files.IncomingFiles.NewUpload;
import com.filesacross.core.files.IncomingFiles.Purpose;
import com.filesacross.core.files.IncomingState;
import com.filesacross.core.files.Upload;
import com.filesacross.core.files.UploadSwitch;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.RunningTries;
import com.filesacross.transfers.directory.Addresses;
import com.filesacross.transfers.requests.RequestLinks.OpenVisit;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jboss.logging.Logger;

/**
 * The files that an Old Practice sends for a Request (FR-16, AD-17). There is one draft for each
 * Request, and everybody who has it open with a code sees and changes the same one. "Send records"
 * makes it a Delivery.
 *
 * <p>Everything that changes something holds the practice, the pack and the link, and asks there
 * whether it is still allowed. The store is asked between two such transactions, never within one.
 * So a part that was signed just before the Request ended can still arrive, and is removed with the
 * rest.
 *
 * <p>Nothing here lets anybody open a file, and nobody of the practice hears of one yet.
 */
@ApplicationScoped
public class Deliveries {

  private static final Logger LOG = Logger.getLogger(Deliveries.class);

  /** For the log. */
  private static final String WHAT = "Files of an old practice";

  /**
   * After "Send records", for files that wait for their checks. The time for unsent files has
   * stopped then (AD-7), and no file is without an end. The story that checks them has its own.
   */
  static final Duration LONGEST_CHECK = Duration.ofDays(7);

  /**
   * For each link, of everything that can ask the store. The page has three parts and two other
   * files on their way at most. One too many is refused at once, so that nobody who waits keeps the
   * places of others, and the page tries it again.
   */
  static final int AT_ONCE = 6;

  private final RunningTries<UUID> asking = new RunningTries<>(AT_ONCE);
  private final StoreQuestions questions;

  /** For each file, so that nothing is completed twice at once. */
  private final RunningTries<UUID> finishing = new RunningTries<>(1);

  private final Transactions transactions;
  private final RequestLinks visits;
  private final UploadLinks links;
  private final RequestLifecycle lifecycle;
  private final IncomingFiles files;
  private final UploadSwitch uploads;
  private final History history;
  private final Clock clock;

  public Deliveries(
      Transactions transactions,
      RequestLinks visits,
      UploadLinks links,
      RequestLifecycle lifecycle,
      IncomingFiles files,
      UploadSwitch uploads,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.visits = visits;
    this.links = links;
    this.lifecycle = lifecycle;
    this.files = files;
    this.uploads = uploads;
    this.history = history;
    this.clock = clock;
    this.questions = new StoreQuestions(clock);
  }

  /**
   * One Request that is open in this browser.
   *
   * @param visiting the token of the browser for this link
   */
  public record Visitor(OpenVisit visit, String visiting) {

    private UUID link() {
      return visit.caller().grant();
    }

    /** Never the token. */
    @Override
    public String toString() {
      return "Visitor " + visit.caller().grant();
    }
  }

  /** What there is now. The page also asks by itself, so it doesn't keep the visit open. */
  public UploadResult see(Visitor by) {
    return !uploads.isOn()
        ? new UploadResult.Off()
        : run(
            by,
            connection -> {
              var held = visits.held(connection, by.visit(), by.visiting(), Action.SEE_UPLOADS);
              return held.isEmpty()
                  ? new UploadResult.NotOpen()
                  : new UploadResult.Shown(shown(connection, held.get().request()));
            });
  }

  private static ShownDelivery shown(Connection connection, UUID request) throws SQLException {
    var limits = IncomingFiles.limits(connection);
    var status = RequestRows.statusOf(connection, request);
    if (isOpen(status)) {
      var draft = DeliveryRows.draft(connection, request);
      return new ShownDelivery(
          true,
          draft.isEmpty() ? List.of() : IncomingFiles.of(connection, draft.get()),
          null,
          limits);
    }
    var sent =
        status == Status.BEING_CHECKED ? DeliveryRows.sent(connection, request).orElse(null) : null;
    return sent == null
        ? new ShownDelivery(false, List.of(), null, limits)
        : new ShownDelivery(false, IncomingFiles.of(connection, sent.id()), sent.sent(), limits);
  }

  /** While a Record can be sent. Whoever asked for help can still do it. */
  private static boolean isOpen(Status status) {
    return status == Status.OPENED || status == Status.CANNOT_UPLOAD;
  }

  /** What to do with a Request whose files can be changed now. */
  private interface WithRequest {
    UploadResult run(Connection connection, UUID request) throws SQLException;
  }

  /** What to do with one file of its draft. */
  private interface WithFile {
    UploadResult run(Connection connection, Upload file) throws SQLException;
  }

  /**
   * In a transaction in which nobody else changes the Request.
   *
   * @param isSending then the address stays as it is, too. Every practice waits for whoever holds
   *     that, so nothing else does
   */
  private UploadResult withHeld(Visitor by, Action action, boolean isSending, WithRequest work) {
    if (!uploads.isOn()) {
      return new UploadResult.Off();
    }
    return run(
        by,
        connection -> {
          PracticeLock.hold(connection);
          var link = links.find(connection, by.visit().caller().grant()).map(Link::subject);
          if (link.isPresent()) {
            if (isSending) {
              Addresses.hold(connection, RequestRows.entryOf(connection, link.get()).orElseThrow());
            }
            // Whoever changes a Request holds its pack, so its status stays as it is found below.
            PackRows.hold(connection, RequestRows.packOf(connection, link.get()).orElseThrow());
          }
          var held = visits.held(connection, by.visit(), by.visiting(), action);
          return held.isEmpty()
              ? new UploadResult.NotOpen()
              : work.run(connection, held.get().request());
        });
  }

  private UploadResult withOpen(Visitor by, Action action, WithRequest work) {
    return withHeld(
        by,
        action,
        false,
        (connection, request) ->
            isOpen(RequestRows.statusOf(connection, request))
                ? work.run(connection, request)
                : new UploadResult.Closed());
  }

  private UploadResult withFile(Visitor by, Action action, UUID file, WithFile work) {
    return withOpen(
        by,
        action,
        (connection, request) -> {
          var draft = DeliveryRows.draft(connection, request);
          var found =
              draft.isEmpty()
                  ? Optional.<Upload>empty()
                  : IncomingFiles.find(connection, draft.get(), file);
          return found.isEmpty()
              ? new UploadResult.NoSuchFile()
              : work.run(connection, found.get());
        });
  }

  /** One that is still being uploaded. */
  private UploadResult withUpload(Visitor by, UUID file, WithFile work) {
    return withFile(
        by,
        Action.UPLOAD_FILE,
        file,
        (connection, found) ->
            found.state() == IncomingState.REMOVING
                ? new UploadResult.NoSuchFile()
                : work.run(connection, found));
  }

  /**
   * Writes a file down. The store hears of it with its first part, so this also works while the
   * store is away, and nobody can send the records without a file that a colleague has chosen.
   */
  public UploadResult add(Visitor by, NewUpload file) {
    return withOpen(
        by,
        Action.UPLOAD_FILE,
        (connection, request) -> {
          var draft = DeliveryRows.draft(connection, request).orElse(null);
          var before = IncomingFiles.ofPress(connection, draft, request, file.press());
          if (before.isEmpty()) {
            var delivery =
                draft == null ? DeliveryRows.begin(connection, request, clock.instant()) : draft;
            before = Optional.of(files.begin(connection, Purpose.RECORD, delivery, request, file));
          }
          return switch (before.get()) {
            case AddedFile.Begun(var id) -> new UploadResult.Added(id);
            case AddedFile.Refused(var why) -> new UploadResult.Refused(why);
            case AddedFile.Limit(var nextAt) -> new UploadResult.Limit(nextAt);
            case AddedFile.Gone() -> new UploadResult.NoSuchFile();
          };
        });
  }

  /** Takes it out of the transaction. */
  private static UploadResult keep(Upload[] found, Upload upload) {
    found[0] = upload;
    return null;
  }

  /** Null when the store knows it now. */
  private UploadResult startIfNew(Visitor by, Upload file) {
    if (!IncomingFiles.isNew(file)) {
      return null;
    }
    var uploadId = files.start(by.visit().scope(), file);
    return withUpload(
        by,
        file.id(),
        (connection, _) -> {
          files.noteStart(connection, file, uploadId);
          return null;
        });
  }

  /**
   * Somebody chose a file again whose upload had stopped. It is another one only when a part
   * differs that both know. A colleague can be sending the same file at this moment, so a part that
   * nobody compared here is just sent again, and {@link #sign} compares it then.
   *
   * @param checksums SHA-256 of the parts that were signed before, of the file that was chosen
   */
  public UploadResult goOn(Visitor by, UUID file, Map<Integer, byte[]> checksums) {
    return asking.run(by.link(), () -> compareAndGoOn(by, file, checksums));
  }

  private UploadResult compareAndGoOn(Visitor by, UUID file, Map<Integer, byte[]> checksums) {
    var found = new Upload[1];
    var end =
        withUpload(
            by,
            file,
            (_, upload) -> {
              if (upload.state() != IncomingState.UPLOADING) {
                return new UploadResult.Continued(true, List.of());
              }
              return IncomingFiles.isOther(upload, checksums)
                  ? new UploadResult.OtherFile()
                  : keep(found, upload);
            });
    if (end != null) {
      return end;
    }
    questions.ask(by.link());
    var arrived = files.look(by.visit().scope(), found[0]);
    if (arrived.isWhole()) {
      var finished = noteWhole(by, found[0], arrived);
      return finished instanceof UploadResult.Done
          ? new UploadResult.Continued(true, List.of())
          : finished;
    }
    return arrived.isLost()
        ? beginAgain(by, found[0], new UploadResult.Continued(false, List.of()))
        : new UploadResult.Continued(
            false, arrived.numbers().stream().filter(checksums::containsKey).toList());
  }

  private UploadResult beginAgain(Visitor by, Upload file, UploadResult answer) {
    return withUpload(
        by,
        file.id(),
        (connection, _) -> {
          files.beginAgain(connection, file);
          return answer;
        });
  }

  /**
   * The address for one part.
   *
   * @param checksum SHA-256 of what will be sent
   */
  public UploadResult sign(Visitor by, UUID file, int number, byte[] checksum) {
    return asking.run(by.link(), () -> signOne(by, file, number, checksum));
  }

  private UploadResult signOne(Visitor by, UUID file, int number, byte[] checksum) {
    var found = new Upload[1];
    var end =
        withUpload(
            by,
            file,
            (connection, upload) -> {
              if (upload.state() != IncomingState.UPLOADING) {
                return new UploadResult.Closed();
              }
              return switch (files.notePart(connection, upload, number, checksum)) {
                case YES -> keep(found, upload);
                case NO_SUCH_PART -> new UploadResult.NoSuchFile();
                case OTHER_FILE -> new UploadResult.OtherFile();
                case TOO_OFTEN -> new UploadResult.TooOften();
              };
            });
    if (end != null) {
      return end;
    }
    var isGiven = false;
    try {
      if (IncomingFiles.isNew(found[0])) {
        end = startIfNew(by, found[0]);
        if (end == null) {
          // As it is now, because another window can have begun it first.
          end = withUpload(by, file, (_, upload) -> keep(found, upload));
        }
        if (end != null) {
          return end;
        }
      }
      var address = files.sign(by.visit().scope(), found[0], number, checksum);
      isGiven = true;
      questions.gaveSignature(by.link());
      return new UploadResult.Signed(address);
    } finally {
      if (!isGiven) {
        giveBack(by, file);
      }
    }
  }

  /** Whatever ended it, also the Request. If this fails, too, one signature more has counted. */
  private void giveBack(Visitor by, UUID file) {
    try {
      run(
          by,
          connection -> {
            PracticeLock.hold(connection);
            IncomingFiles.giveBack(connection, file);
            return null;
          });
    } catch (RuntimeException e) {
      LOG.errorf("A signature that was never given still counts: %s", ErrorSummary.of(e));
    }
  }

  /** The page thinks that everything was sent. Only the store knows. */
  public UploadResult finish(Visitor by, UUID file) {
    return asking.run(by.link(), () -> finishing.run(file, () -> finishOne(by, file)));
  }

  private UploadResult finishOne(Visitor by, UUID file) {
    var found = new Upload[1];
    var end =
        withUpload(
            by,
            file,
            (_, upload) ->
                upload.state() == IncomingState.UPLOADING
                    ? keep(found, upload)
                    : new UploadResult.Done());
    if (end != null) {
      return end;
    }
    questions.ask(by.link());
    var arrived = files.look(by.visit().scope(), found[0]);
    if (arrived.isWhole()) {
      return noteWhole(by, found[0], arrived);
    }
    var missing = IncomingFiles.missing(found[0], arrived);
    if (arrived.isLost()) {
      return beginAgain(by, found[0], new UploadResult.PartsMissing(missing));
    }
    if (!missing.isEmpty()) {
      return new UploadResult.PartsMissing(missing);
    }
    var whole = files.complete(by.visit().scope(), found[0], arrived);
    return noteWhole(by, found[0], new Arrived(whole, List.of(), false));
  }

  private UploadResult noteWhole(Visitor by, Upload file, Arrived arrived) {
    return withUpload(
        by,
        file.id(),
        (connection, now) ->
            now.state() != IncomingState.UPLOADING
                    || files.finish(connection, file, arrived.whole())
                ? new UploadResult.Done()
                : new UploadResult.NoSuchFile());
  }

  /** Whoever has the Request open can remove any file of the draft. */
  public UploadResult remove(Visitor by, UUID file) {
    return withFile(
        by,
        Action.REMOVE_UPLOAD,
        file,
        (connection, found) -> {
          if (found.state() != IncomingState.REMOVING) {
            files.remove(connection, found);
          }
          return new UploadResult.Done();
        });
  }

  /**
   * "Send records": all files of the draft become one Delivery, however often it comes and from how
   * many windows. It doesn't wait for the checks of the files.
   *
   * @param shown the files that the page showed, so that nobody sends one that they didn't see
   * @param typed the name of whoever sends it
   * @param press made by the page before its first try, and the same with each repeat
   */
  public UploadResult send(
      Visitor by, UUID press, Collection<UUID> shown, String typed, DeliveryKind kind) {
    var name = TypedName.clean(typed);
    return withHeld(
        by,
        Action.SEND_RECORDS,
        true,
        (connection, request) -> {
          if (DeliveryRows.hasPress(connection, request, press)) {
            return new UploadResult.Shown(shown(connection, request));
          }
          if (!isOpen(RequestRows.statusOf(connection, request))) {
            return new UploadResult.Closed();
          }
          if (TypedName.isMissing(name)) {
            return new UploadResult.NameMissing();
          }
          if (TypedName.isTooLong(name)) {
            return new UploadResult.NameTooLong();
          }
          var draft = DeliveryRows.draft(connection, request);
          var there =
              draft.isEmpty() ? List.<Upload.Shown>of() : IncomingFiles.of(connection, draft.get());
          if (there.isEmpty()
              || !there.stream()
                  .map(Upload.Shown::id)
                  .collect(Collectors.toSet())
                  .equals(Set.copyOf(shown))) {
            return new UploadResult.FilesChanged();
          }
          if (there.stream().anyMatch(file -> file.state() == IncomingState.UPLOADING)) {
            return new UploadResult.NotReady();
          }
          var now = clock.instant();
          DeliveryRows.send(connection, draft.get(), kind, name, press, now);
          IncomingFiles.keepUntil(connection, draft.get(), now.plus(LONGEST_CHECK));
          lifecycle.change(connection, Actor.VISITOR, request, Status.BEING_CHECKED, null);
          history.record(
              connection,
              HistoryEvent.RECORDS_SENT,
              Actor.VISITOR,
              request,
              Detail.of(Detail.Name.FILES, there.size()),
              Detail.of(Detail.Name.CHOICE, kind));
          return new UploadResult.Shown(shown(connection, request));
        });
  }

  private UploadResult run(Visitor by, Transactions.Work<UploadResult> work) {
    return LimitedTime.run(transactions, by.visit().scope(), WHAT, work);
  }
}
