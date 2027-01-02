package com.filesacross.server.disposal;

import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.History;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.server.config.ClockProducer;
import com.filesacross.server.config.Settings;
import com.filesacross.transfers.requests.Disposal;
import com.filesacross.transfers.requests.Disposal.Result;
import java.io.PrintStream;
import java.time.Clock;
import java.util.EnumMap;
import javax.sql.DataSource;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * The private command that deletes what nobody needs any more (AD-3, AD-6). A timer runs it once a
 * day. It uses a database role of its own, whose password the running server never has. It says
 * only how many there were, and IDs of ours for those that somebody must look at.
 */
public final class DisposeCommand {

  public static final String NAME = "dispose";

  private final Disposal disposal;
  private final PrintStream out;

  DisposeCommand(DataSource database, Clock clock, PrintStream out) {
    this.disposal = new Disposal(new Transactions(database), new Gate(), new History(clock), clock);
    this.out = out;
  }

  public static DisposeCommand of(Settings settings, PrintStream out) {
    var database = new PGSimpleDataSource();
    database.setUrl(settings.get(Settings.DB_URL));
    database.setUser(settings.get(Settings.DISPOSAL_DB_USER));
    database.setPassword(settings.get(Settings.DISPOSAL_DB_PASSWORD));
    return new DisposeCommand(database, ClockProducer.shared(), out);
  }

  /** False when somebody must look at something. The rest is deleted all the same. */
  public boolean run() {
    var counts = new EnumMap<Result, Integer>(Result.class);
    var isFine = true;
    for (var due : disposal.due(new Caller.ServerCommand())) {
      try {
        var result = disposal.delete(due);
        counts.merge(result, 1, Integer::sum);
        if (result == Result.IN_DOUBT) {
          out.printf(
              "Request %s was not deleted: the database says that it must stay%n", due.request());
          isFine = false;
        } else if (result == Result.WAITS_TOO_LONG) {
          out.printf(
              "Request %s still waits, more than 3 days after it was due, because an unfinished file of"
                  + " its form can't be removed%n",
              due.request());
          isFine = false;
        }
      } catch (RuntimeException e) {
        out.printf(
            "Request %s could not be deleted, and the next run tries again: %s%n",
            due.request(), ErrorSummary.of(e));
        isFine = false;
      }
    }
    out.printf(
        "Deleted unsigned requests: %d. Waiting until their unfinished files are gone: %d%n",
        counts.getOrDefault(Result.DELETED, 0),
        counts.getOrDefault(Result.WAITS_FOR_FILES, 0)
            + counts.getOrDefault(Result.WAITS_TOO_LONG, 0));
    return isFine;
  }
}
