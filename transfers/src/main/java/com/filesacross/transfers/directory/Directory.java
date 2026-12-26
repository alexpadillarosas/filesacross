package com.filesacross.transfers.directory;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The Old Practices that every practice can choose from (AD-14). The gate has already said that
 * this is allowed. No answer may say who added an entry, or when.
 */
@ApplicationScoped
public class Directory {

  /** Of a search, and of the entries that look like a new one. */
  private static final int MOST = 10;

  /**
   * @param more whether others fit too, which only more words can find
   * @param tooShort whether it was too little to search for
   * @param tooLong whether it was too much
   */
  public record Found(
      List<DirectoryEntry> entries, boolean more, boolean tooShort, boolean tooLong) {

    static final Found TOO_SHORT = new Found(List.of(), false, true, false);
    static final Found TOO_LONG = new Found(List.of(), false, false, true);
  }

  private final Transactions transactions;
  private final History history;
  private final Clock clock;

  public Directory(Transactions transactions, History history, Clock clock) {
    this.transactions = transactions;
    this.history = history;
    this.clock = clock;
  }

  /**
   * By a part of the name, suburb, state or phone number. A small spelling mistake doesn't matter.
   *
   * @param typed or null
   */
  public Found search(PracticeScope scope, String typed) {
    var text = TypedName.clean(typed);
    return run(scope, connection -> DirectoryRows.search(connection, text, MOST));
  }

  /** What would be saved, and what looks like it. It saves nothing. */
  public EntryResult check(PracticeScope scope, NewEntry.Typed typed) {
    return run(
        scope,
        connection -> {
          var checked = NewEntry.check(connection, typed);
          if (!checked.wrong().isEmpty()) {
            return new EntryResult.Wrong(checked.wrong());
          }
          var similar = Similar.to(connection, checked);
          return new EntryResult.CanBeAdded(checked.entry(), similar.shown(), similar.more());
        });
  }

  /**
   * It can be used at once. One that looks like others is marked for the Super Admin.
   *
   * @param form the same each time that this form is sent
   * @param shown the similar entries that the person has seen, and doesn't mean
   */
  public EntryResult add(
      PracticeScope scope, SignedIn who, UUID form, NewEntry.Typed typed, Set<UUID> shown) {
    return run(
        scope,
        connection -> {
          var checked = NewEntry.check(connection, typed);
          if (!checked.wrong().isEmpty()) {
            return new EntryResult.Wrong(checked.wrong());
          }
          var entry = checked.entry();
          PracticeLock.hold(connection, clock, who, Action.ADD_SHARED_ENTRY);
          var earlier = Additions.ofForm(connection, form);
          if (earlier.isPresent()) {
            return earlier.get().isSameAs(entry)
                ? new EntryResult.Added(earlier.get().entry())
                : new EntryResult.FormUsed(earlier.get().entry());
          }
          var now = clock.instant();
          var wait = Additions.waitUntil(connection, now);
          if (wait.isPresent()) {
            return new EntryResult.Limit(wait.get());
          }
          var before = Similar.to(connection, checked);
          if (before.hasOneBesides(shown)) {
            return before.result();
          }
          Additions.holdPerson(connection, who.person());
          PracticeLock.check(connection, clock, who, Action.ADD_SHARED_ENTRY);
          onlyOneAtATime(connection);
          // Again, because another practice can have added one meanwhile.
          var similar = Similar.to(connection, checked);
          if (similar.hasOneBesides(shown)) {
            return similar.result();
          }
          // Not from Ids, whose IDs tell everybody when they were made.
          var id = UUID.randomUUID();
          var isDoubtful =
              !similar.shown().isEmpty()
                  || checked.likeness().hasTooManyWords()
                  || Doubtful.is(entry.name(), entry.suburb());
          DirectoryRows.add(connection, id, entry, isDoubtful);
          Additions.add(connection, id, who.person(), form, now, entry.email());
          history.record(
              connection, HistoryEvent.SHARED_ENTRY_ADDED, Actor.person(who.person()), id);
          return new EntryResult.Added(
              new DirectoryEntry(
                  id,
                  entry.name(),
                  entry.suburb(),
                  entry.state(),
                  entry.phone(),
                  entry.listing(),
                  null));
        });
  }

  /**
   * The entries that look like a new one.
   *
   * @param shown the first of them
   */
  private record Similar(List<DirectoryEntry> shown, boolean more) {

    static Similar to(Connection connection, NewEntry.Checked checked) throws SQLException {
      var all = DirectoryRows.similar(connection, checked.entry(), checked.likeness());
      return new Similar(all.stream().limit(MOST).toList(), all.size() > MOST);
    }

    boolean hasOneBesides(Set<UUID> seen) {
      return shown.stream().anyMatch(one -> !seen.contains(one.id()));
    }

    EntryResult result() {
      return new EntryResult.Similar(shown, more);
    }
  }

  /**
   * Those with these IDs, in the transaction of whoever asks. An ID that nothing has is left out.
   */
  public static Map<UUID, DirectoryEntry> entries(Connection connection, Collection<UUID> ids)
      throws SQLException {
    return DirectoryRows.withIds(connection, ids);
  }

  /** As the search and the comparisons see a text: without capitals, accents and signs. */
  public static String wordsOf(Connection connection, String typed) throws SQLException {
    return DirectoryRows.wordsOf(connection, typed);
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, "The Directory", work);
  }

  /**
   * So that two practices at the same moment can't both miss the other one. Always taken after the
   * own practice, and only when nothing else is left to wait for.
   */
  private static void onlyOneAtATime(Connection connection) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT pg_advisory_xact_lock(hashtext('filesacross new directory entry'))")) {
      question.execute();
    }
  }
}
