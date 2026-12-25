package com.filesacross.core.jobs;

import com.filesacross.core.access.AccessCodes;
import com.filesacross.core.access.Grants;
import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.InboxRows;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.signin.ExpiredSignIns;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import org.jboss.logging.Logger;

/**
 * Removes expired links, codes, sessions and remembered computers: one job for each practice
 * (AD-3), a row in the job table (AD-10). It is safe to repeat.
 */
@ApplicationScoped
public class CleanUp {

  private static final Logger LOG = Logger.getLogger(CleanUp.class);

  static final Duration CLAIM = Duration.ofMinutes(5);
  static final Duration PAUSE = Duration.ofHours(1);

  private final Transactions transactions;
  private final ExpiredSignIns expired;
  private final Grants grants;
  private final Gate gate;
  private final Clock clock;

  public CleanUp(
      Transactions transactions, ExpiredSignIns expired, Grants grants, Gate gate, Clock clock) {
    this.transactions = transactions;
    this.expired = expired;
    this.grants = grants;
    this.gate = gate;
    this.clock = clock;
  }

  public void runDue() {
    var due =
        transactions.run(
            PracticeScope.NONE, connection -> Lookups.dueCleanUps(connection, clock.instant()));
    for (var one : due) {
      try {
        if (transactions.run(one.scope(), this::claim)) {
          transactions.run(one.scope(), this::work);
        }
      } catch (RuntimeException e) {
        // The other practices don't wait for it. It is due again when its claim runs out.
        LOG.errorf("The clean-up of practice %s failed: %s", one.id(), ErrorSummary.of(e));
      }
    }
  }

  /** False when another worker has it. The first claim of a practice also makes its row. */
  private boolean claim(Connection connection) throws SQLException {
    var now = clock.instant();
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.job (type, due_at) VALUES ('CLEAN_UP', ?)
            ON CONFLICT (practice_id, type) DO UPDATE SET due_at = excluded.due_at
              WHERE job.due_at <= ?\
            """)) {
      change.setObject(1, now.plus(CLAIM).atOffset(ZoneOffset.UTC));
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      return change.executeUpdate() == 1;
    }
  }

  private Void work(Connection connection) throws SQLException {
    var worker = new Caller.Worker(PracticeStates.current(connection));
    if (gate.decide(worker, Action.REMOVE_EXPIRED_SIGN_INS) != Decision.ALLOWED) {
      throw new IllegalStateException("The gate refuses the clean-up");
    }
    var now = clock.instant();
    expired.remove(connection, now);
    AccessCodes.deleteOld(connection, now);
    grants.removeOld(connection, now);
    InboxRows.deleteEnded(connection);
    try (var change =
        connection.prepareStatement(
            "UPDATE core.job SET due_at = ?, done_at = ? WHERE type = 'CLEAN_UP'")) {
      change.setObject(1, now.plus(PAUSE).atOffset(ZoneOffset.UTC));
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
      return null;
    }
  }
}
