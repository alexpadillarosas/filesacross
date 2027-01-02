package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.files.IncomingFiles;
import com.filesacross.core.files.IncomingFiles.Arrived;
import com.filesacross.core.files.IncomingState;
import com.filesacross.core.files.Upload;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.RunningTries;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * How a file gets from a browser to the store, part by part, whoever sends it: an Old Practice
 * ({@link Deliveries}) or Staff ({@link PaperUploads}). Those two say who may do what, and hold
 * what nobody else may change meanwhile. The store is never asked in a transaction.
 */
final class UploadSteps {

  private static final Logger LOG = Logger.getLogger(UploadSteps.class);

  /**
   * For each sender, of everything that can ask the store. The page has three parts and two other
   * files on their way at most. One too many is refused at once, so that nobody who waits keeps the
   * places of others, and the page tries it again.
   */
  static final int AT_ONCE = 6;

  private final RunningTries<UUID> asking = new RunningTries<>(AT_ONCE);
  private final StoreQuestions questions;

  /** For each file, so that nothing is completed twice at once. */
  private final RunningTries<UUID> finishing = new RunningTries<>(1);

  private final Transactions transactions;
  private final IncomingFiles files;
  private final String what;

  /**
   * @param what for the log
   */
  UploadSteps(Transactions transactions, IncomingFiles files, Clock clock, String what) {
    this.transactions = transactions;
    this.files = files;
    this.what = what;
    this.questions = new StoreQuestions(clock);
  }

  /** What to do with one file that is still being uploaded. */
  @FunctionalInterface
  interface WithFile {
    UploadResult run(Connection connection, Upload file) throws SQLException;
  }

  /** As above, for what only some senders do. */
  @FunctionalInterface
  interface Known {
    void run(Connection connection) throws SQLException;
  }

  /** Whoever sends files: one link, or one person of a practice. */
  interface Sender {

    /** Whose questions to the store are counted together. */
    UUID id();

    PracticeScope scope();

    /**
     * In a transaction of its own, in which nobody else changes the file. Every time anew, whether
     * this sender may still do it, and whether the file is still there.
     */
    UploadResult withUpload(UUID file, WithFile work);

    /** A file is whole now, in the transaction that says so. */
    default void arrived(Connection connection) throws SQLException {}
  }

  /** Takes it out of the transaction. */
  private static UploadResult keep(Upload[] found, Upload upload) {
    found[0] = upload;
    return null;
  }

  /** Null when the store knows it now. */
  private UploadResult startIfNew(Sender by, Upload file) {
    if (!IncomingFiles.isNew(file)) {
      return null;
    }
    var uploadId = files.start(by.scope(), file);
    return by.withUpload(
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
   * @param known what else to do when it is this file
   */
  UploadResult goOn(Sender by, UUID file, Map<Integer, byte[]> checksums, Known known) {
    return asking.run(by.id(), () -> compareAndGoOn(by, file, checksums, known));
  }

  private UploadResult compareAndGoOn(
      Sender by, UUID file, Map<Integer, byte[]> checksums, Known known) {
    var found = new Upload[1];
    var end =
        by.withUpload(
            file,
            (connection, upload) -> {
              if (upload.state() != IncomingState.UPLOADING) {
                return new UploadResult.Continued(true, List.of());
              }
              if (IncomingFiles.isOther(upload, checksums)) {
                return new UploadResult.OtherFile();
              }
              known.run(connection);
              return keep(found, upload);
            });
    if (end != null) {
      return end;
    }
    questions.ask(by.id());
    var arrived = files.look(by.scope(), found[0]);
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

  private UploadResult beginAgain(Sender by, Upload file, UploadResult answer) {
    return by.withUpload(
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
  UploadResult sign(Sender by, UUID file, int number, byte[] checksum) {
    return asking.run(by.id(), () -> signOne(by, file, number, checksum));
  }

  private UploadResult signOne(Sender by, UUID file, int number, byte[] checksum) {
    var found = new Upload[1];
    var end =
        by.withUpload(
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
          end = by.withUpload(file, (_, upload) -> keep(found, upload));
        }
        if (end != null) {
          return end;
        }
      }
      var address = files.sign(by.scope(), found[0], number, checksum);
      isGiven = true;
      questions.gaveSignature(by.id());
      return new UploadResult.Signed(address);
    } finally {
      if (!isGiven) {
        giveBack(by, file);
      }
    }
  }

  /** Whatever ended it, also the Request. If this fails, too, one signature more has counted. */
  private void giveBack(Sender by, UUID file) {
    try {
      LimitedTime.run(
          transactions,
          by.scope(),
          what,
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
  UploadResult finish(Sender by, UUID file) {
    return asking.run(by.id(), () -> finishing.run(file, () -> finishOne(by, file)));
  }

  private UploadResult finishOne(Sender by, UUID file) {
    var found = new Upload[1];
    var end =
        by.withUpload(
            file,
            (_, upload) ->
                upload.state() == IncomingState.UPLOADING
                    ? keep(found, upload)
                    : new UploadResult.Done());
    if (end != null) {
      return end;
    }
    questions.ask(by.id());
    var arrived = files.look(by.scope(), found[0]);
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
    var whole = files.complete(by.scope(), found[0], arrived);
    return noteWhole(by, found[0], new Arrived(whole, List.of(), false));
  }

  private UploadResult noteWhole(Sender by, Upload file, Arrived arrived) {
    return by.withUpload(
        file.id(),
        (connection, now) -> {
          if (now.state() != IncomingState.UPLOADING) {
            return new UploadResult.Done();
          }
          if (!files.finish(connection, file, arrived.whole())) {
            return new UploadResult.NoSuchFile();
          }
          by.arrived(connection);
          return new UploadResult.Done();
        });
  }
}
