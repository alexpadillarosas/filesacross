package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.files.FileVault;
import com.filesacross.core.files.FileVault.KeptFile;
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
import java.util.UUID;

/** Gives the people of a practice what their Patients signed there. */
@ApplicationScoped
public class SignedForms {

  private final Transactions transactions;
  private final FileVault files;
  private final History history;
  private final Clock clock;

  public SignedForms(Transactions transactions, FileVault files, History history, Clock clock) {
    this.transactions = transactions;
    this.files = files;
    this.history = history;
    this.clock = clock;
  }

  /** Either the file, or why it can't be opened. */
  private record Found(KeptFile file, SignedFormResult instead) {}

  /**
   * The Signed Form of a SigningPack. It says everything about the Patient, so it counts as opening
   * each of its Requests, and each time counts. The file is compared with what was signed before
   * anybody gets it.
   *
   * @throws com.filesacross.core.TemporarilyUnavailableException when the store doesn't answer.
   *     Then nothing was recorded
   */
  public SignedFormResult open(PracticeScope scope, SignedIn who, UUID pack) {
    var asked =
        run(
            scope,
            connection -> {
              var requests = RequestRows.holdAll(connection, pack);
              var file = SignedFormRows.fileOf(connection, pack);
              // Before the store is asked for nothing. What counts is asked again below.
              var wait = OpeningRows.waitUntil(connection, clock, who, requests.size());
              var found =
                  requests.isEmpty() || file.isEmpty()
                      ? new Found(null, new SignedFormResult.NotFound())
                      : wait.isPresent()
                          ? new Found(null, new SignedFormResult.Limit(wait.get()))
                          : find(connection, file.get());
              PracticeLock.check(connection, clock, who, Action.SEE_REQUEST);
              return found;
            });
    if (asked.instead() != null) {
      return asked.instead();
    }
    // Outside of both transactions, because it can be slow.
    var content = files.read(asked.file());
    return run(
        scope,
        connection -> {
          var result =
              content.isPresent()
                  ? give(connection, who, pack, asked.file(), content.get())
                  : refuse(connection, who, pack, asked.file());
          // Whoever was removed meanwhile gets nothing, and nothing is recorded.
          PracticeLock.check(connection, clock, who, Action.SEE_REQUEST);
          return result;
        });
  }

  /** While the file is known to be another one, the store isn't asked each time. */
  private Found find(Connection connection, UUID id) throws SQLException {
    var file = FileVault.find(connection, id).orElseThrow();
    return files.mayRead(connection, file)
        ? new Found(file, null)
        : new Found(null, new SignedFormResult.Changed());
  }

  private SignedFormResult give(
      Connection connection, SignedIn who, UUID pack, KeptFile file, byte[] content)
      throws SQLException {
    var requests = RequestRows.holdAll(connection, pack);
    files.noteFits(connection, file);
    var wait = OpeningRows.record(connection, clock, who, requests, null);
    if (wait.isPresent()) {
      return new SignedFormResult.Limit(wait.get());
    }
    history.record(connection, HistoryEvent.SIGNED_FORM_OPENED, Actor.person(who.person()), pack);
    return new SignedFormResult.Opened(content);
  }

  private SignedFormResult refuse(Connection connection, SignedIn who, UUID pack, KeptFile file)
      throws SQLException {
    if (files.noteChanged(connection, file)) {
      history.record(
          connection, HistoryEvent.SIGNED_FORM_CHANGED, Actor.person(who.person()), pack);
    }
    return new SignedFormResult.Changed();
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, "Opening a signed form", work);
  }
}
