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
import com.filesacross.core.files.RefusedFiles;
import com.filesacross.core.files.RefusedWhy;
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
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.RunningTries;
import com.filesacross.transfers.directory.Addresses;
import com.filesacross.transfers.requests.MissingFiles.Added;
import com.filesacross.transfers.requests.RequestLinks.Held;
import com.filesacross.transfers.requests.RequestLinks.OpenVisit;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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
   * For each link, of everything that can ask the store. The page has three parts and two other
   * files on their way at most. One too many is refused at once, so that nobody who waits keeps the
   * places of others, and the page tries it again.
   */
  static final int AT_ONCE = 6;

  /**
   * How often one Request can be sent within 24 hours, after each way back of its files. Each time
   * writes several entries in the History of the practice.
   */
  static final int SENT_A_DAY = 20;

  /** The same for what the History says about files that somebody took away. */
  static final int GONE_A_DAY = 20;

  private static final List<HistoryEvent> GONE =
      List.of(HistoryEvent.FILE_NOT_THEIRS, HistoryEvent.SENT_FILE_REMOVED);

  private static final Duration DAY = Duration.ofDays(1);

  private final RunningTries<UUID> asking = new RunningTries<>(AT_ONCE);
  private final StoreQuestions questions;

  /** For each file, so that nothing is completed twice at once. */
  private final RunningTries<UUID> finishing = new RunningTries<>(1);

  private final Transactions transactions;
  private final RequestLinks visits;
  private final UploadLinks links;
  private final RequestLifecycle lifecycle;
  private final IncomingFiles files;
  private final FileNotices notices;
  private final DraftEnd drafts;
  private final UploadSwitch uploads;
  private final History history;
  private final Clock clock;

  public Deliveries(
      Transactions transactions,
      RequestLinks visits,
      UploadLinks links,
      RequestLifecycle lifecycle,
      IncomingFiles files,
      FileNotices notices,
      DraftEnd drafts,
      UploadSwitch uploads,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.visits = visits;
    this.links = links;
    this.lifecycle = lifecycle;
    this.files = files;
    this.notices = notices;
    this.drafts = drafts;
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
                  : new UploadResult.Shown(shown(connection, held.get()));
            });
  }

  private ShownDelivery shown(Connection connection, Held held) throws SQLException {
    var request = held.request();
    var limits =
        Added.of(connection, request, held.link()).leftOf(IncomingFiles.limits(connection));
    var stage = FilesStage.of(connection, request);
    if (stage == FilesStage.OPEN) {
      var draft = DeliveryRows.draft(connection, request);
      return draft.isEmpty()
          ? empty(connection, held, true, limits)
          : shown(
              connection,
              true,
              held,
              draft.get(),
              null,
              DeliveryRows.returned(connection, request)
                  .map(DeliveryRows.Returned::why)
                  .orElse(null),
              null,
              limits);
    }
    var sent =
        stage == FilesStage.CHECKING ? DeliveryRows.sent(connection, request).orElse(null) : null;
    if (sent == null) {
      return empty(connection, held, false, limits);
    }
    var progress = DeliveryProgress.of(connection, request, sent, clock.instant());
    return shown(
        connection,
        false,
        held,
        sent.id(),
        sent.sent(),
        null,
        progress.hasQuestion() ? progress.end() : null,
        limits);
  }

  private ShownDelivery empty(
      Connection connection, Held held, boolean isOpen, IncomingFiles.Limits limits)
      throws SQLException {
    return new ShownDelivery(
        isOpen,
        held.isFinishing(),
        List.of(),
        Set.of(),
        List.of(),
        null,
        null,
        null,
        null,
        limits,
        adding(connection, held));
  }

  /** Null for every link but one that is only for missing files. */
  private ShownDelivery.Adding adding(Connection connection, Held held) throws SQLException {
    return held.link().isForAdding()
        ? MissingFiles.shown(
            connection,
            held.request(),
            held.link(),
            Added.of(connection, held.request(), held.link())
                .isFull(IncomingFiles.limits(connection)),
            clock.instant())
        : null;
  }

  private ShownDelivery shown(
      Connection connection,
      boolean isOpen,
      Held held,
      UUID delivery,
      ShownDelivery.Sent sent,
      ReturnedWhy returned,
      Instant answerBy,
      IncomingFiles.Limits limits)
      throws SQLException {
    // In this order, one that is refused between the two is found twice, and never missing.
    var files = IncomingFiles.of(connection, delivery);
    var refused = RefusedFiles.of(connection, delivery);
    var gone = refused.stream().map(RefusedFiles.Shown::id).collect(Collectors.toSet());
    return new ShownDelivery(
        isOpen,
        held.isFinishing(),
        files.stream().filter(file -> !gone.contains(file.id())).toList(),
        IncomingFiles.late(connection, delivery, clock.instant()),
        refused,
        sent,
        returned,
        answerBy,
        isOpen ? IncomingFiles.keptUntil(connection, delivery) : null,
        limits,
        adding(connection, held));
  }

  private static boolean isOpen(Connection connection, UUID request) throws SQLException {
    return FilesStage.of(connection, request) == FilesStage.OPEN;
  }

  /** What to do with a Request whose files can be changed now. */
  private interface WithRequest {
    UploadResult run(Connection connection, Held held) throws SQLException;
  }

  /** What to do with the files that were added or sent last. Nothing changes them meanwhile. */
  private interface WithDelivery {
    UploadResult run(Connection connection, Held held, UUID delivery, boolean isSent)
        throws SQLException;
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
          return held.isEmpty() ? new UploadResult.NotOpen() : work.run(connection, held.get());
        });
  }

  private UploadResult withOpen(Visitor by, Action action, WithRequest work) {
    return withHeld(
        by,
        action,
        false,
        (connection, held) ->
            isOpen(connection, held.request())
                ? work.run(connection, held)
                : new UploadResult.Closed());
  }

  /** Before or after "Send records". */
  private UploadResult withDelivery(Visitor by, Action action, WithDelivery work) {
    return withHeld(
        by,
        action,
        false,
        (connection, held) -> {
          var request = held.request();
          var stage = FilesStage.of(connection, request);
          var isSent = stage == FilesStage.CHECKING;
          if (stage == FilesStage.NONE) {
            return new UploadResult.Closed();
          }
          var delivery =
              isSent
                  ? DeliveryRows.sent(connection, request).map(DeliveryRows.Row::id)
                  : DeliveryRows.draft(connection, request);
          if (delivery.isEmpty()) {
            return new UploadResult.NoSuchFile();
          }
          IncomingFiles.hold(connection, delivery.get());
          return work.run(connection, held, delivery.get(), isSent);
        });
  }

  private UploadResult withFile(Visitor by, Action action, UUID file, WithFile work) {
    return withOpen(
        by,
        action,
        (connection, held) -> {
          var found = fileOf(connection, held, file);
          return found.isEmpty()
              ? new UploadResult.NoSuchFile()
              : work.run(connection, found.get());
        });
  }

  /** One of the draft. */
  private static Optional<Upload> fileOf(Connection connection, Held held, UUID file)
      throws SQLException {
    var draft = DeliveryRows.draft(connection, held.request());
    return draft.isEmpty() ? Optional.empty() : IncomingFiles.find(connection, draft.get(), file);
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
   * Writes a file down, unless the time of the link is over. The store hears of it with its first
   * part, so this also works while the store is away, and nobody can send the records without a
   * file that a colleague has chosen.
   *
   * @param replaces one that wasn't accepted, or null. It is forgotten only when this one arrives
   */
  public UploadResult add(Visitor by, NewUpload file, UUID replaces) {
    return withOpen(
        by,
        Action.UPLOAD_FILE,
        (connection, held) -> {
          var request = held.request();
          var draft = DeliveryRows.draft(connection, request).orElse(null);
          var before = IncomingFiles.ofPress(connection, draft, request, file.press());
          // A repeat of one that was begun in time still hears what became of it.
          if (before.isEmpty() && held.isFinishing()) {
            return new UploadResult.Closed();
          }
          if (before.isEmpty()) {
            var added = Added.of(connection, request, held.link());
            if (added.isFull(IncomingFiles.limits(connection))) {
              return new UploadResult.Refused(AddedFile.Why.TOO_MANY);
            }
            var delivery =
                draft == null ? DeliveryRows.begin(connection, request, held.at()) : draft;
            before =
                Optional.of(
                    files.begin(
                        connection,
                        Purpose.RECORD,
                        delivery,
                        added.deliveries(),
                        request,
                        file,
                        held.at()));
            if (before.get() instanceof AddedFile.Begun begun) {
              RefusedFiles.addedAnother(connection, delivery);
              forgetIfOnlyNotTheirs(connection, delivery, begun.file());
              if (replaces != null) {
                RefusedFiles.replace(connection, replaces, begun.file());
              }
            }
          }
          return switch (before.get()) {
            case AddedFile.Begun(var id) -> new UploadResult.Added(id);
            case AddedFile.Refused(var why) -> new UploadResult.Refused(why);
            case AddedFile.Limit(var nextAt) -> new UploadResult.Limit(nextAt);
            case AddedFile.Gone() -> new UploadResult.NoSuchFile();
          };
        });
  }

  /** Whoever begins again with another file doesn't need what was somebody else's any more. */
  private static void forgetIfOnlyNotTheirs(Connection connection, UUID delivery, UUID begun)
      throws SQLException {
    if (IncomingFiles.of(connection, delivery).stream().allMatch(file -> file.id().equals(begun))
        && RefusedFiles.of(connection, delivery).stream()
            .allMatch(refused -> refused.why() == RefusedWhy.NOT_THEIRS)) {
      RefusedFiles.forgetNotTheirs(connection, delivery);
    }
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
   * @param replaces as for a new one
   */
  public UploadResult goOn(Visitor by, UUID file, Map<Integer, byte[]> checksums, UUID replaces) {
    return asking.run(by.link(), () -> compareAndGoOn(by, file, checksums, replaces));
  }

  private UploadResult compareAndGoOn(
      Visitor by, UUID file, Map<Integer, byte[]> checksums, UUID replaces) {
    var found = new Upload[1];
    var end =
        withUpload(
            by,
            file,
            (connection, upload) -> {
              if (upload.state() != IncomingState.UPLOADING) {
                return new UploadResult.Continued(true, List.of());
              }
              if (IncomingFiles.isOther(upload, checksums)) {
                return new UploadResult.OtherFile();
              }
              if (replaces != null) {
                RefusedFiles.replace(connection, replaces, file);
              }
              return keep(found, upload);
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

  /**
   * Whoever has the Request open can remove any file, also after "Send records". Then one must be
   * left: without any, {@link #cancel} is what they want. After the time of the link, removing the
   * last one of a draft ends the Request for them: nothing is left to finish then.
   */
  public UploadResult remove(Visitor by, UUID file) {
    return withDelivery(
        by,
        Action.REMOVE_UPLOAD,
        (connection, held, delivery, isSent) -> {
          var found = IncomingFiles.find(connection, delivery, file);
          if (found.isEmpty()) {
            return new UploadResult.NoSuchFile();
          }
          if (found.get().state() == IncomingState.REMOVING) {
            return new UploadResult.Done();
          }
          if (isSent && IncomingFiles.of(connection, delivery).size() == 1) {
            return new UploadResult.LastFile();
          }
          files.remove(connection, found.get());
          if (isSent) {
            recordGone(connection, HistoryEvent.SENT_FILE_REMOVED, held.request(), clock.instant());
            if (found.get().state() == IncomingState.NEEDS_CONFIRMATION) {
              noteAnswered(connection, held.request(), delivery);
            }
          } else {
            drafts.forgetIfOver(connection, held.request());
          }
          return new UploadResult.Done();
        });
  }

  /**
   * That a file is gone, for whoever asked for it. Somebody who adds and removes very many doesn't
   * fill the History.
   */
  private void recordGone(Connection connection, HistoryEvent event, UUID request, Instant now)
      throws SQLException {
    var most = History.nthLast(connection, request, GONE, GONE_A_DAY);
    if (most.isEmpty() || !now.isBefore(most.get().plus(DAY))) {
      recordOne(connection, event, request, now);
    }
  }

  private void recordOne(Connection connection, HistoryEvent event, UUID request, Instant now)
      throws SQLException {
    history.recordAt(
        connection, now, event, Actor.VISITOR, request, Detail.of(Detail.Name.FILES, 1));
  }

  /** What the email asks is asked as long as anything of it is open. */
  private void noteAnswered(Connection connection, UUID request, UUID delivery)
      throws SQLException {
    DeliveryRows.noteAnswered(connection, delivery, clock.instant());
    if (RefusedFiles.open(connection, delivery).count() == 0
        && IncomingFiles.progress(connection, delivery).asking() == 0) {
      notices.endQuestion(connection, request);
    }
  }

  /**
   * Somebody looked into a file and says whether it is about the Patient. Only a file with a
   * question has an answer, and the first one counts. The same one again changes nothing.
   *
   * <p>In a draft, a "yes" is only how the file stands: whoever sends it says so with their name.
   * After "Send records" it counts at once, so it needs the name of whoever gives it. After a "no",
   * the file is deleted at once.
   *
   * @param typed the name, or null. Only needed for a "yes" after "Send records"
   */
  public UploadResult confirm(Visitor by, UUID file, boolean isTheirs, String typed) {
    var name = TypedName.clean(typed == null ? "" : typed);
    return withDelivery(
        by,
        Action.CONFIRM_FILE,
        (connection, held, delivery, isSent) -> {
          var request = held.request();
          var found =
              IncomingFiles.of(connection, delivery).stream()
                  .filter(one -> one.id().equals(file))
                  .findFirst();
          if (found.isEmpty() || found.get().state() != IncomingState.NEEDS_CONFIRMATION) {
            return answeredBefore(connection, held, delivery, file, isTheirs);
          }
          var now = clock.instant();
          if (!isTheirs) {
            files.notTheirs(connection, delivery, found.get());
            recordGone(connection, HistoryEvent.FILE_NOT_THEIRS, request, now);
          } else {
            if (isSent && TypedName.isMissing(name)) {
              return new UploadResult.NameMissing();
            }
            if (isSent && TypedName.isTooLong(name)) {
              return new UploadResult.NameTooLong();
            }
            IncomingFiles.confirm(connection, file);
            if (isSent) {
              RefusedFiles.isRight(connection, file);
              ConfirmationRows.add(connection, request, List.of(found.get()), name, now);
              recordOne(connection, HistoryEvent.FILES_CONFIRMED, request, now);
            }
          }
          if (isSent) {
            if (IncomingFiles.of(connection, delivery).isEmpty()) {
              giveBack(connection, held, delivery, ReturnedWhy.NOT_THEIRS);
              if (endsWith(held)) {
                // With this answer the link ended, so nobody sees a name with it any more.
                return new UploadResult.NotOpen();
              }
            } else {
              noteAnswered(connection, request, delivery);
            }
          } else {
            drafts.forgetIfOver(connection, request);
          }
          return new UploadResult.Shown(shown(connection, held));
        });
  }

  /** Nothing is asked about it now. */
  private UploadResult answeredBefore(
      Connection connection, Held held, UUID delivery, UUID file, boolean isTheirs)
      throws SQLException {
    var isConfirmed =
        IncomingFiles.of(connection, delivery).stream()
            .anyMatch(one -> one.id().equals(file) && one.isConfirmed());
    var isNotTheirs =
        RefusedFiles.of(connection, delivery).stream()
            .anyMatch(one -> one.id().equals(file) && one.why() == RefusedWhy.NOT_THEIRS);
    if (!isConfirmed && !isNotTheirs) {
      return new UploadResult.NoSuchFile();
    }
    return isConfirmed == isTheirs
        ? new UploadResult.Shown(shown(connection, held))
        : new UploadResult.Answered();
  }

  /** Takes a "yes" back. Once it was sent, somebody has said it with their name, and it stays. */
  public UploadResult askAgain(Visitor by, UUID file) {
    return withDelivery(
        by,
        Action.CONFIRM_FILE,
        (connection, held, delivery, isSent) -> {
          if (isSent) {
            return new UploadResult.Closed();
          }
          var isAsked =
              IncomingFiles.of(connection, delivery).stream()
                  .anyMatch(one ->
                      one.id().equals(file)
                          && (one.state() == IncomingState.NEEDS_CONFIRMATION
                              || one.isConfirmed()));
          if (!isAsked) {
            return new UploadResult.NoSuchFile();
          }
          files.askAgain(connection, file);
          return new UploadResult.Shown(shown(connection, held));
        });
  }

  /**
   * Goes on without a file that wasn't accepted, before or after "Send records". The practice will
   * see that the Record isn't complete. What was sent goes on once nothing is asked any more.
   */
  public UploadResult leaveOut(Visitor by, UUID file) {
    return withDelivery(
        by,
        Action.LEAVE_OUT_UPLOAD,
        (connection, held, delivery, isSent) -> {
          var request = held.request();
          var refused =
              RefusedFiles.of(connection, delivery).stream()
                  .filter(one -> one.id().equals(file))
                  .findFirst();
          if (refused.isEmpty()) {
            // The first time can have forgotten it, and then this finds it done.
            return IncomingFiles.wasThere(connection, request, file)
                    && !RefusedFiles.isReplaced(connection, delivery, file)
                    && IncomingFiles.of(connection, delivery).stream()
                        .noneMatch(one -> one.id().equals(file))
                ? new UploadResult.Shown(shown(connection, held))
                : new UploadResult.NoSuchFile();
          }
          // All of them are held, so the last one can't be refused at the same moment.
          if (IncomingFiles.of(connection, delivery).isEmpty()) {
            return new UploadResult.LastFile();
          }
          if (isSent) {
            DeliveryWork.noteRefused(connection, history, request, delivery);
          }
          RefusedFiles.leaveOut(connection, delivery, refused.get(), clock.instant());
          if (isSent) {
            noteLeftOut(connection, request, delivery);
          }
          return new UploadResult.Shown(shown(connection, held));
        });
  }

  /**
   * The answer is complete when it is about each of them, and is written down once. While something
   * is still asked, {@link DeliveryWork} asks again about what was refused since the last email.
   */
  private void noteLeftOut(Connection connection, UUID request, UUID delivery) throws SQLException {
    if (RefusedFiles.open(connection, delivery).count() == 0) {
      recordLeftOut(connection, request, delivery);
    }
    RefusedFiles.forgetNames(connection, delivery);
    noteAnswered(connection, request, delivery);
  }

  /** The practice hears of each file that was left out, once, whenever that was. */
  private void recordLeftOut(Connection connection, UUID request, UUID delivery)
      throws SQLException {
    var count = RefusedFiles.noteLeftOut(connection, delivery);
    if (count > 0) {
      history.record(
          connection,
          HistoryEvent.FILES_LEFT_OUT,
          Actor.VISITOR,
          request,
          Detail.of(Detail.Name.FILES, count));
    }
  }

  /**
   * Whoever wants to replace what wasn't accepted after "Send records" goes on with a draft: with
   * the same files, their results, and the time of new ones. Only an open refusal allows that.
   * Whoever comes too late, or a second time, sees how it is now. Once the time of the link is
   * over, nobody can replace anything: the others can only be sent without it.
   */
  public UploadResult takeBack(Visitor by) {
    return withHeld(
        by,
        Action.TAKE_BACK_UPLOADS,
        false,
        (connection, held) -> {
          var request = held.request();
          var stage = FilesStage.of(connection, request);
          if (stage == FilesStage.OPEN) {
            return new UploadResult.Shown(shown(connection, held));
          }
          var sent =
              stage == FilesStage.CHECKING
                  ? DeliveryRows.sent(connection, request).map(DeliveryRows.Row::id)
                  : Optional.<UUID>empty();
          // A draft again would have the whole time of new files, and could get others.
          if (sent.isEmpty() || held.isFinishing()) {
            return new UploadResult.Closed();
          }
          IncomingFiles.hold(connection, sent.get());
          if (RefusedFiles.open(connection, sent.get()).count() > 0) {
            giveBack(connection, held, sent.get(), ReturnedWhy.REPLACING);
          }
          return new UploadResult.Shown(shown(connection, held));
        });
  }

  /**
   * Nothing is sent after all, whatever the checks say. The files, their results and the answers
   * stay, in a draft. Only what the page showed is stopped: a colleague can have sent it again.
   *
   * @param sentAt when that was sent
   */
  public UploadResult cancel(Visitor by, Instant sentAt) {
    return withHeld(
        by,
        Action.TAKE_BACK_UPLOADS,
        false,
        (connection, held) -> {
          var request = held.request();
          var stage = FilesStage.of(connection, request);
          if (stage == FilesStage.NONE) {
            return new UploadResult.Closed();
          }
          var sent =
              stage == FilesStage.CHECKING
                  ? DeliveryRows.sent(connection, request)
                      .filter(row -> row.sent().at().equals(sentAt))
                  : Optional.<DeliveryRows.Row>empty();
          if (sent.isPresent()) {
            IncomingFiles.hold(connection, sent.get().id());
            giveBack(connection, held, sent.get().id(), ReturnedWhy.CANCELLED);
          }
          return new UploadResult.Shown(shown(connection, held));
        });
  }

  /** Whether the link ends as soon as nothing is sent any more: nobody can add another one. */
  private static boolean endsWith(Held held) {
    return held.link().isForAdding() && held.isFinishing();
  }

  private void giveBack(Connection connection, Held held, UUID delivery, ReturnedWhy why)
      throws SQLException {
    var request = held.request();
    var now = clock.instant();
    DeliveryWork.noteRefused(connection, history, request, delivery);
    DeliveryRows.giveBack(connection, delivery, why, now);
    var end = now.plus(SettingValues.time(connection, Setting.UNSENT_UPLOAD));
    var oldest = IncomingFiles.progress(connection, delivery).oldest();
    if (oldest != null) {
      var latest = oldest.plus(IncomingFiles.LONGEST_KEPT);
      IncomingFiles.keepUntil(connection, delivery, end.isBefore(latest) ? end : latest);
    }
    lifecycle.noteFilesBack(connection, Actor.VISITOR, request);
    if (why != ReturnedWhy.NOT_THEIRS) {
      history.record(connection, HistoryEvent.FILES_TAKEN_BACK, Actor.VISITOR, request);
    }
    if (endsWith(held)) {
      // The time to add a missing file is over, and nothing is left that was sent before.
      lifecycle.endAdding(connection, Actor.VISITOR, request, false);
    } else {
      // Without a file that can still be sent, nobody needs what was refused.
      drafts.forgetIfOver(connection, request);
    }
  }

  /**
   * "Send records": all files of the draft become one Delivery, however often it comes and from how
   * many windows. It doesn't wait for the checks of the files, but one that wasn't accepted must be
   * replaced or left out first, and one that somebody must look at can't be sent before. Whoever
   * sends them says, with their name, whose those are that somebody had to look at.
   *
   * @param shown the files that the page showed, so that nobody sends one that they didn't see
   * @param confirmed those of them that the page showed as confirmed. Whoever sends them says so
   *     with their name, and a colleague can have said so since
   * @param typed the name of whoever sends it
   * @param press made by the page before its first try, and the same with each repeat
   * @param kind or null for a missing file, which is of the same kind as what arrived before
   */
  public UploadResult send(
      Visitor by,
      UUID press,
      Collection<UUID> shown,
      Collection<UUID> confirmed,
      String typed,
      DeliveryKind kind) {
    var name = TypedName.clean(typed);
    return withHeld(
        by,
        Action.SEND_RECORDS,
        true,
        (connection, held) -> {
          var request = held.request();
          if (DeliveryRows.hasPress(connection, request, press)) {
            return new UploadResult.Shown(shown(connection, held));
          }
          if (!isOpen(connection, request)) {
            return new UploadResult.Closed();
          }
          var sentAs = held.link().isForAdding() ? kindBefore(connection, request) : kind;
          if (sentAs == null) {
            return new UploadResult.KindMissing();
          }
          if (TypedName.isMissing(name)) {
            return new UploadResult.NameMissing();
          }
          if (TypedName.isTooLong(name)) {
            return new UploadResult.NameTooLong();
          }
          var now = clock.instant();
          var most =
              History.nthLast(connection, request, List.of(HistoryEvent.RECORDS_SENT), SENT_A_DAY);
          if (most.isPresent() && now.isBefore(most.get().plus(DAY))) {
            return new UploadResult.Limit(most.get().plus(DAY));
          }
          var draft = DeliveryRows.draft(connection, request);
          if (draft.isPresent()) {
            // Either this sees a refusal, or whoever refuses sees what was sent. One in whose place
            // another file came isn't found here. It counts again when that one goes.
            IncomingFiles.hold(connection, draft.get());
            if (RefusedFiles.of(connection, draft.get()).stream()
                .anyMatch(
                    refused -> !refused.isLeftOut() && refused.why() != RefusedWhy.NOT_THEIRS)) {
              return new UploadResult.FilesRefused();
            }
          }
          var there =
              draft.isEmpty() ? List.<Upload.Shown>of() : IncomingFiles.of(connection, draft.get());
          if (there.isEmpty() || !idsOf(there).equals(Set.copyOf(shown))) {
            return new UploadResult.FilesChanged();
          }
          if (there.stream().anyMatch(file -> file.state() == IncomingState.UPLOADING)) {
            return new UploadResult.NotReady();
          }
          // They are held since above. A question that comes later finds what was sent.
          if (there.stream().anyMatch(file -> file.state() == IncomingState.NEEDS_CONFIRMATION)) {
            return new UploadResult.FilesWaiting();
          }
          var vouchedFor = there.stream().filter(Upload.Shown::isConfirmed).toList();
          if (!idsOf(vouchedFor).equals(Set.copyOf(confirmed))) {
            return new UploadResult.FilesChanged();
          }
          DeliveryRows.send(connection, draft.get(), sentAs, name, press, now);
          var progress =
              DeliveryProgress.of(
                  connection, request, DeliveryRows.sent(connection, request).orElseThrow(), now);
          IncomingFiles.keepUntil(connection, draft.get(), progress.end().plus(DeliveryWork.NET));
          lifecycle.noteFilesSent(connection, request);
          history.record(
              connection,
              HistoryEvent.RECORDS_SENT,
              Actor.VISITOR,
              request,
              Detail.of(Detail.Name.FILES, there.size()),
              Detail.of(Detail.Name.CHOICE, sentAs));
          // Also what was left out before anybody but the sender could hear of it.
          recordLeftOut(connection, request, draft.get());
          RefusedFiles.forgetNames(connection, draft.get());
          RefusedFiles.forgetNotTheirs(connection, draft.get());
          if (!vouchedFor.isEmpty()) {
            for (var file : vouchedFor) {
              // Before, the yes could still be taken back.
              RefusedFiles.isRight(connection, file.id());
            }
            ConfirmationRows.add(connection, request, vouchedFor, name, now);
            history.recordAt(
                connection,
                now,
                HistoryEvent.FILES_CONFIRMED,
                Actor.VISITOR,
                request,
                Detail.of(Detail.Name.FILES, vouchedFor.size()));
          }
          return new UploadResult.Shown(shown(connection, held));
        });
  }

  /** Nobody is asked again what the Record is that a missing file belongs to. */
  private static DeliveryKind kindBefore(Connection connection, UUID request) throws SQLException {
    return ReleaseRows.rounds(connection, request).getFirst().kind();
  }

  private static Set<UUID> idsOf(List<Upload.Shown> files) {
    return files.stream().map(Upload.Shown::id).collect(Collectors.toSet());
  }

  private UploadResult run(Visitor by, Transactions.Work<UploadResult> work) {
    return LimitedTime.run(transactions, by.visit().scope(), WHAT, work);
  }
}
