package com.filesacross.core.outside;

import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.log.ErrorSummary;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.jboss.logging.Logger;

/**
 * Writes what waits in {@link OutsideLog}, the oldest first, in a thread of its own. When it stops
 * between writing an entry and removing its row, the same entry is written again, which changes
 * nothing.
 */
@ApplicationScoped
public class OutsideWork {

  private static final Logger LOG = Logger.getLogger(OutsideWork.class);

  /** Then it looks again what waits, and whether that is late. */
  static final Duration LONGEST_RUN = Duration.ofSeconds(30);

  /** After a failure. */
  static final Duration AFTER_FAULT = Duration.ofMinutes(1);

  /** When the oldest entry waits longer, somebody must look. Said again as often. */
  static final Duration LATE = Duration.ofMinutes(15);

  private final Transactions transactions;
  private final OutsideStore store;
  private final Clock clock;
  private volatile boolean stopping;

  /** Only in the thread that runs it. */
  private Instant nextTry = Instant.MIN;

  private Instant nextWarning = Instant.MIN;

  /**
   * Those that the store refused, so that they hold back no other one. They stay in the database.
   * Each is tried again when {@link #LATE} has passed, because a later program can take it.
   */
  private final Set<UUID> refused = new HashSet<>();

  private Instant refusedUntil = Instant.MIN;

  public OutsideWork(Transactions transactions, OutsideStore store, Clock clock) {
    this.transactions = transactions;
    this.store = store;
    this.clock = clock;
  }

  /** The entry under way is finished, and no other one begins. */
  public void stop() {
    stopping = true;
  }

  /**
   * It stops at the first failure, so that no entry is there before an older one. Only one that is
   * refused for good is passed over.
   */
  public void runDue() {
    if (clock.instant().isBefore(nextTry)) {
      return;
    }
    if (!clock.instant().isBefore(refusedUntil)) {
      refused.clear();
      refusedUntil = clock.instant().plus(LATE);
    }
    var end = clock.instant().plus(LONGEST_RUN);
    var waiting = find();
    while (!waiting.entries().isEmpty()) {
      for (var one : waiting.entries()) {
        if (stopping) {
          return;
        }
        if (!clock.instant().isBefore(end)) {
          warnWhenLate(find());
          return;
        }
        if (!write(one)) {
          nextTry = clock.instant().plus(AFTER_FAULT);
          warnWhenLate(find());
          return;
        }
      }
      waiting = find();
    }
  }

  private Lookups.OutsideEntries find() {
    return transactions.run(
        PracticeScope.NONE, connection -> Lookups.outsideEntries(connection, refused));
  }

  private boolean write(Lookups.Due one) {
    try {
      var entry = transactions.run(one.scope(), connection -> read(connection, one.id()));
      if (entry.isPresent()) {
        store.add(entry.get());
        transactions.run(
            one.scope(),
            connection -> {
              remove(connection, one.id());
              return null;
            });
      }
      return true;
    } catch (EntryRefusedException _) {
      refused.add(one.id());
      // In fixed words, as below. The ID says nothing about anybody.
      LOG.errorf(
          "The log outside the database refuses the entry %s, and it stays in the database",
          one.id());
      return true;
    } catch (RuntimeException e) {
      LOG.warnf("An entry of the log outside the database waits: %s", ErrorSummary.of(e));
      return false;
    }
  }

  private static Optional<OutsideEntry> read(Connection connection, UUID id) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT line_id, number, kind, practice_id, subject_id, mark, happened_at
            FROM core.outside_entry WHERE id = ?\
            """)) {
      question.setObject(1, id);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new OutsideEntry(
                    answer.getObject(1, UUID.class),
                    answer.getLong(2),
                    id,
                    kindOf(answer.getString(3)),
                    answer.getObject(4, UUID.class),
                    answer.getObject(5, UUID.class),
                    answer.getObject(6, UUID.class),
                    answer.getObject(7, OffsetDateTime.class).toInstant()))
            // Another server wrote it.
            : Optional.empty();
      }
    }
  }

  /** A later release can have added one that this one doesn't know, and nobody may guess it. */
  private static OutsideEntry.Kind kindOf(String name) {
    return Stream.of(OutsideEntry.Kind.values())
        .filter(kind -> kind.name().equals(name))
        .findAny()
        .orElseThrow(() -> new EntryRefusedException("An unknown kind"));
  }

  private static void remove(Connection connection, UUID id) throws SQLException {
    try (var change = connection.prepareStatement("DELETE FROM core.outside_entry WHERE id = ?")) {
      change.setObject(1, id);
      change.executeUpdate();
    }
  }

  /** In fixed words, which infra/README.md explains. */
  private void warnWhenLate(Lookups.OutsideEntries waiting) {
    var now = clock.instant();
    if (waiting.count() > 0
        && waiting.oldest().isBefore(now.minus(LATE))
        && !now.isBefore(nextWarning)) {
      nextWarning = now.plus(LATE);
      LOG.errorf(
          "The log outside the database is late: %d entries wait, the oldest for more than %d minutes",
          waiting.count(), LATE.toMinutes());
    }
  }
}
