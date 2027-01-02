package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.files.AddedFile;
import com.filesacross.core.files.IncomingFiles;
import com.filesacross.core.files.IncomingFiles.NewUpload;
import com.filesacross.core.files.IncomingFiles.Purpose;
import com.filesacross.core.files.IncomingState;
import com.filesacross.core.files.RefusedFiles;
import com.filesacross.core.files.Upload;
import com.filesacross.core.files.UploadSwitch;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Staff attach the scan of a form that somebody signed on paper (FR-8). It arrives, and is checked,
 * as the files of an Old Practice. There is one at a time for each Request, and a new one takes its
 * place. It is no signature: only {@link PaperForms#confirm} makes it one.
 */
@ApplicationScoped
public class PaperUploads {

  /** For the log. */
  private static final String WHAT = "The scan of a form on paper";

  private final Transactions transactions;
  private final IncomingFiles files;
  private final UploadSwitch uploads;
  private final History history;
  private final Clock clock;
  private final UploadSteps steps;

  public PaperUploads(
      Transactions transactions,
      IncomingFiles files,
      UploadSwitch uploads,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.files = files;
    this.uploads = uploads;
    this.history = history;
    this.clock = clock;
    this.steps = new UploadSteps(transactions, files, clock, WHAT);
  }

  /** One person of a practice, and the Request that the paper is for. */
  public record Attaching(PracticeScope scope, SignedIn who, UUID request) {}

  /** What there is now. Nothing for a Request that isn't in this practice. */
  public Optional<PaperScan> see(Attaching by) {
    return LimitedTime.run(
        transactions,
        by.scope(),
        WHAT,
        connection -> {
          var request = by.request();
          var pack = RequestRows.packOf(connection, request);
          var found =
              pack.isEmpty()
                  ? Optional.<PaperScan>empty()
                  : Optional.of(
                      scan(connection, by, PackRows.read(connection, pack.get()).orElseThrow()));
          PracticeLock.check(connection, clock, by.who(), Action.SEE_REQUEST);
          return found;
        });
  }

  private PaperScan scan(Connection connection, Attaching by, SigningPack pack)
      throws SQLException {
    var request = by.request();
    var file = IncomingFiles.of(connection, request).stream().findFirst().orElse(null);
    var refused = RefusedFiles.of(connection, request).stream().findFirst();
    return new PaperScan(
        uploads.isOn() && pack.canBeSigned() && pack.request(request).isWaiting(),
        file,
        file != null
            && IncomingFiles.late(connection, request, clock.instant()).contains(file.id()),
        file == null ? refused.map(RefusedFiles.Shown::why).orElse(null) : null,
        IncomingFiles.keptUntil(connection, request),
        file != null
            && History.has(
                connection, HistoryEvent.PAPER_FORM_OPENED, request, by.who().person(), file.id()),
        IncomingFiles.limits(connection, Purpose.PAPER_FORM));
  }

  @FunctionalInterface
  private interface Work {
    UploadResult run(Connection connection) throws SQLException;
  }

  /** In a transaction in which the Request goes on waiting for a signature. */
  private UploadResult withWaiting(Attaching by, Work work) {
    if (!uploads.isOn()) {
      return new UploadResult.Off();
    }
    return LimitedTime.run(
        transactions,
        by.scope(),
        WHAT,
        connection -> {
          PracticeLock.hold(connection, clock, by.who(), Action.ATTACH_PAPER_FORM);
          var pack = RequestRows.packOf(connection, by.request());
          if (pack.isEmpty()) {
            return new UploadResult.NotOpen();
          }
          // Whoever changes a Request holds its pack.
          PackRows.hold(connection, pack.get());
          var found = PackRows.read(connection, pack.get()).orElseThrow();
          return found.canBeSigned() && found.request(by.request()).isWaiting()
              ? work.run(connection)
              : new UploadResult.Closed();
        });
  }

  /** Writes it down. The store hears of it with its first part. */
  public UploadResult add(Attaching by, NewUpload file) {
    return withWaiting(
        by,
        connection -> {
          var request = by.request();
          var added =
              files.begin(
                  connection,
                  Purpose.PAPER_FORM,
                  request,
                  List.of(),
                  request,
                  file,
                  clock.instant());
          return switch (added) {
            case AddedFile.Begun(var id) -> {
              // Nobody needs to know any more what was wrong with the last one.
              RefusedFiles.forget(connection, request);
              yield new UploadResult.Added(id);
            }
            case AddedFile.Refused(var why) -> new UploadResult.Refused(why);
            case AddedFile.Limit(var nextAt) -> new UploadResult.Limit(nextAt);
            case AddedFile.Gone() -> new UploadResult.NoSuchFile();
          };
        });
  }

  /** What is the same for every file that a browser sends, by {@link UploadSteps}. */
  private final class Sender implements UploadSteps.Sender {

    private final Attaching by;

    private Sender(Attaching by) {
      this.by = by;
    }

    @Override
    public UUID id() {
      return by.who().person();
    }

    @Override
    public PracticeScope scope() {
      return by.scope();
    }

    @Override
    public UploadResult withUpload(UUID file, UploadSteps.WithFile work) {
      return withWaiting(
          by,
          connection -> {
            var found = find(connection, by, file);
            return found.isEmpty()
                ? new UploadResult.NoSuchFile()
                : work.run(connection, found.get());
          });
    }

    /** Whoever finishes it attached it. A file that never arrives is nothing. */
    @Override
    public void arrived(Connection connection) throws SQLException {
      history.record(
          connection,
          HistoryEvent.PAPER_FORM_ATTACHED,
          Actor.person(by.who().person()),
          by.request());
    }
  }

  private static Optional<Upload> find(Connection connection, Attaching by, UUID file)
      throws SQLException {
    return IncomingFiles.find(connection, by.request(), file)
        .filter(one -> one.state() != IncomingState.REMOVING);
  }

  /** See {@link UploadSteps#goOn}. */
  public UploadResult goOn(Attaching by, UUID file, Map<Integer, byte[]> checksums) {
    return steps.goOn(new Sender(by), file, checksums, _ -> {});
  }

  /** See {@link UploadSteps#sign}. */
  public UploadResult sign(Attaching by, UUID file, int number, byte[] checksum) {
    return steps.sign(new Sender(by), file, number, checksum);
  }

  /** See {@link UploadSteps#finish}. */
  public UploadResult finish(Attaching by, UUID file) {
    return steps.finish(new Sender(by), file);
  }

  /** Also for one that is gone. */
  public UploadResult remove(Attaching by, UUID file) {
    return withWaiting(
        by,
        connection -> {
          var found = find(connection, by, file);
          if (found.isPresent()) {
            files.remove(connection, found.get());
          }
          return new UploadResult.Done();
        });
  }
}
