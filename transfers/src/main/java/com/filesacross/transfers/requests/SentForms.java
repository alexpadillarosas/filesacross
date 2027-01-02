package com.filesacross.transfers.requests;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.files.FileVault;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.jobs.TimedWork;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeStates;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * Locks each Signed Form in the store once something was sent with it, and each receipt that an Old
 * Practice got, and moves the end of the lock on (AD-7). Not in the transaction that sends, because
 * the store can be slow or fail. That a form stays doesn't depend on it: nothing here removes one
 * that was kept, locked or not.
 */
@ApplicationScoped
public class SentForms implements TimedWork {

  private static final Logger LOG = Logger.getLogger(SentForms.class);

  /**
   * A lock that ends within this time comes first. So a new form, or a store that fails for one of
   * them, never lets an old lock run out.
   */
  private static final Duration SOON = Duration.ofDays(14);

  /** One after the other. Then the store itself doesn't work, and the next run tries again. */
  private static final int MOST_FAILURES = 3;

  private final Transactions transactions;
  private final FileVault files;
  private final Gate gate;
  private final Clock clock;

  public SentForms(Transactions transactions, FileVault files, Gate gate, Clock clock) {
    this.transactions = transactions;
    this.files = files;
    this.gate = gate;
    this.clock = clock;
  }

  @Override
  public void run(PracticeScope practice, Instant end) {
    var failures = 0;
    for (var file : transactions.run(practice, this::due)) {
      if (failures >= MOST_FAILURES || !clock.instant().isBefore(end)) {
        return;
      }
      try {
        files.lock(practice, file);
        failures = 0;
      } catch (RuntimeException e) {
        // It is due again in the next run. infra/README.md names these words.
        failures++;
        LOG.errorf("A signed form or a receipt wasn't locked: %s: %s", file, ErrorSummary.of(e));
      }
    }
  }

  /** Locks that end soon, then forms without a lock, and then the other locks. */
  private List<UUID> due(Connection connection) throws SQLException {
    var worker = new Caller.Worker(PracticeStates.current(connection));
    if (gate.decide(worker, Action.LOCK_SENT_FILES) != Decision.ALLOWED) {
      throw new IllegalStateException("The gate refuses the lock of files");
    }
    try (var question =
        connection.prepareStatement(
            """
            SELECT s.id FROM core.stored_file s
            WHERE (s.locked_until IS NULL OR s.locked_until < ?)
              AND (EXISTS (SELECT FROM transfers.receipt c WHERE c.file_id = s.id)
                OR EXISTS (SELECT FROM transfers.signed_form f JOIN transfers.request r
                    ON r.pack_id = f.pack_id
                  WHERE f.file_id = s.id AND r.sent_to IS NOT NULL)
                OR EXISTS (SELECT FROM transfers.paper_form f JOIN transfers.request r
                    ON r.id = f.request_id
                  WHERE f.file_id = s.id AND r.sent_to IS NOT NULL))
            ORDER BY CASE WHEN s.locked_until < ? THEN 1 WHEN s.locked_until IS NULL THEN 2 ELSE 3 END,
              s.locked_until, s.id\
            """)) {
      var now = clock.instant();
      question.setObject(1, now.plus(FileVault.LOCK_AGAIN).atOffset(ZoneOffset.UTC));
      question.setObject(2, now.plus(SOON).atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        var due = new ArrayList<UUID>();
        while (answer.next()) {
          due.add(answer.getObject(1, UUID.class));
        }
        return due;
      }
    }
  }
}
