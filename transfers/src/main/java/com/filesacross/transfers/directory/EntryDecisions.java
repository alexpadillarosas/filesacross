package com.filesacross.transfers.directory;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.people.Names;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The entries that look like an earlier one, and what the Super Admin decides about each.
 * Everything refuses to send to such an entry until then. The gate has already said that this is
 * allowed.
 *
 * <p>After {@link EntryDecision#SAME} the entry is closed at once. Its Requests follow later, one
 * practice after the other, by a job that looks for them. So nothing here depends on a practice,
 * and the answer never says whether there are any.
 */
@ApplicationScoped
public class EntryDecisions {

  /** Of the list, and of those that look like one entry. */
  private static final int MOST = 50;

  /**
   * @param more whether others came later
   */
  public record Waiting(List<WaitingEntry> entries, boolean more) {}

  /**
   * One that waits, or what was decided about it.
   *
   * @param waiting null when it was decided
   * @param similar first those that could stay, then those that wait, then those that were
   *     rejected, and of each the most similar ones first
   * @param more whether others look like it too
   * @param decision null while it waits
   * @param staying the entry that stays, or null when they aren't the same
   */
  public record Opened(
      WaitingEntry waiting,
      List<LookAlike> similar,
      boolean more,
      EntryDecision decision,
      DirectoryEntry staying) {}

  /**
   * @param tooShort whether it was too little to search for
   * @param tooLong whether it was too much
   */
  public record Others(List<LookAlike> entries, boolean more, boolean tooShort, boolean tooLong) {}

  private final Transactions transactions;
  private final History history;
  private final Clock clock;

  public EntryDecisions(Transactions transactions, History history, Clock clock) {
    this.transactions = transactions;
    this.history = history;
    this.clock = clock;
  }

  private record Found(UUID entry, UUID practice) {}

  /**
   * The oldest first.
   *
   * @param after the entry after which to go on, also when it was decided meanwhile, or null
   */
  public Waiting waiting(UUID after) {
    var found = run(PracticeScope.PLATFORM, connection -> find(connection, null, after, MOST + 1));
    var wanted = found.stream().limit(MOST).toList();
    var entries = new HashMap<UUID, WaitingEntry>();
    // The lookup gives only IDs. Each practice is read in a transaction of its own (AD-3).
    wanted.stream()
        .collect(
            Collectors.groupingBy(
                Found::practice, Collectors.mapping(Found::entry, Collectors.toList())))
        .forEach((practice, ofPractice) ->
            read(practice, ofPractice).forEach(one -> entries.put(one.entry().id(), one)));
    return new Waiting(
        wanted.stream().map(one -> entries.get(one.entry())).flatMap(Stream::ofNullable).toList(),
        found.size() > MOST);
  }

  /** Nothing when there is no such entry, or when it never waited. */
  public Optional<Opened> open(UUID entry) {
    var found =
        run(
            PracticeScope.PLATFORM,
            connection -> find(connection, entry, null, 1).stream().findFirst());
    var waiting = found.flatMap(one -> read(one.practice(), List.of(entry)).stream().findFirst());
    Optional<Opened> opened =
        run(
            PracticeScope.PLATFORM,
            connection -> {
              var one = DirectoryRows.withIds(connection, List.of(entry)).get(entry);
              var decided = one == null ? Optional.<Decided>empty() : decidedAbout(connection, one);
              if (decided.isPresent()) {
                return Optional.of(
                    new Opened(
                        null, List.of(), false, decided.get().decision(), decided.get().staying()));
              }
              if (waiting.isEmpty()) {
                return Optional.empty();
              }
              var similar = Similar.to(connection, one);
              return Optional.of(
                  new Opened(waiting.get(), similar.shown(connection), similar.more(), null, null));
            });
    return opened.map(all ->
        new Opened(
            all.waiting(), withBehind(all.similar()), all.more(), all.decision(), all.staying()));
  }

  /**
   * By words, because one that waits for its unusual letters looks like none. Those that can't be
   * chosen any more aren't found.
   *
   * @param typed or null
   */
  public Optional<Others> search(UUID entry, String typed) {
    var text = TypedName.clean(typed);
    Optional<Others> others =
        run(
            PracticeScope.PLATFORM,
            connection -> {
              var one = DirectoryRows.withIds(connection, List.of(entry)).get(entry);
              if (one == null || !DirectoryRows.isWaiting(connection, entry)) {
                return Optional.empty();
              }
              var found = DirectoryRows.search(connection, text, Directory.MOST);
              return Optional.of(
                  new Others(
                      compared(
                          connection,
                          one,
                          found.entries().stream()
                              .filter(other -> !other.id().equals(entry))
                              .toList()),
                      found.more(),
                      found.tooShort(),
                      found.tooLong()));
            });
    return others.map(
        all -> new Others(withBehind(all.entries()), all.more(), all.tooShort(), all.tooLong()));
  }

  /**
   * One short transaction. Before it is over nothing has happened, and afterwards everything finds
   * out by itself.
   *
   * @param staying the entry that stays, only for {@link EntryDecision#SAME}
   * @param shown the entries that look like it and that the person has seen, also through a search
   */
  public DecisionResult decide(
      SignedIn superAdmin, UUID entry, EntryDecision decision, UUID staying, Set<UUID> shown) {
    if ((decision == EntryDecision.SAME) != (staying != null)) {
      throw new IllegalArgumentException("Exactly the same one has an entry that stays");
    }
    var result =
        run(
            PracticeScope.PLATFORM,
            connection -> decide(connection, superAdmin, entry, decision, staying, shown));
    return result instanceof DecisionResult.NewSimilar(var similar, var more)
        ? new DecisionResult.NewSimilar(withBehind(similar), more)
        : result;
  }

  private DecisionResult decide(
      Connection connection,
      SignedIn superAdmin,
      UUID entry,
      EntryDecision decision,
      UUID staying,
      Set<UUID> shown)
      throws SQLException {
    var one = DirectoryRows.withIds(connection, List.of(entry)).get(entry);
    var before = answerWhenDecided(connection, one, decision, staying);
    if (before.isPresent()) {
      return before.get();
    }
    // It is slow, so it comes first before everybody else must wait.
    var similar = Similar.to(connection, one);
    if (similar.hasOneBesides(shown, decision)) {
      return similar.result(connection, shown);
    }
    if (entry.equals(staying)) {
      return new DecisionResult.StayingWaits();
    }
    Directory.onlyOneAtATime(connection);
    // Everything can have changed while this waited.
    var now = DirectoryRows.withIds(connection, List.of(entry)).get(entry);
    var since = answerWhenDecided(connection, now, decision, staying);
    if (since.isPresent()) {
      return since.get();
    }
    // The last time, and before the entries are held, because whoever sends waits for those. From
    // here on nothing else can look like it: a new entry and every other decision take the lock
    // above, and nothing else changes what is compared.
    var similarNow = Similar.to(connection, now);
    if (similarNow.hasOneBesides(shown, decision)) {
      return similarNow.result(connection, shown);
    }
    Addresses.holdAll(connection, staying == null ? Set.of(entry) : Set.of(entry, staying));
    PracticeLock.check(connection, clock, superAdmin, Action.DECIDE_WAITING_ENTRY);
    if (decision == EntryDecision.SAME) {
      var other = DirectoryRows.withIds(connection, List.of(staying)).get(staying);
      if (other == null || other.sameAs() != null || other.isRejected()) {
        return new DecisionResult.StayingGone();
      }
      if (DirectoryRows.isWaiting(connection, staying)) {
        return new DecisionResult.StayingWaits();
      }
      if (DirectoryRows.wasUsed(connection, entry)) {
        return new DecisionResult.InUse();
      }
    }
    DirectoryRows.decide(connection, entry, decision, staying);
    history.record(
        connection,
        switch (decision) {
          case DIFFERENT -> HistoryEvent.SHARED_ENTRY_APPROVED;
          case SAME -> HistoryEvent.SHARED_ENTRY_MERGED;
          case REJECTED -> HistoryEvent.SHARED_ENTRY_REJECTED;
        },
        Actor.person(superAdmin.person()),
        entry);
    return new DecisionResult.Done();
  }

  private record Decided(EntryDecision decision, DirectoryEntry staying) {}

  /** Nothing while it waits, and nothing for one that never waited. */
  private static Optional<Decided> decidedAbout(Connection connection, DirectoryEntry entry)
      throws SQLException {
    if (entry.sameAs() != null) {
      return Optional.of(
          new Decided(
              EntryDecision.SAME,
              DirectoryRows.withIds(connection, List.of(entry.sameAs())).get(entry.sameAs())));
    }
    if (entry.isRejected()) {
      return Optional.of(new Decided(EntryDecision.REJECTED, null));
    }
    // The entry itself doesn't say that it waited once, because every practice sees it.
    return History.nthLast(connection, entry.id(), List.of(HistoryEvent.SHARED_ENTRY_APPROVED), 1)
        .map(_ -> new Decided(EntryDecision.DIFFERENT, null));
  }

  /** Nothing while it waits. */
  private static Optional<DecisionResult> answerWhenDecided(
      Connection connection, DirectoryEntry entry, EntryDecision decision, UUID staying)
      throws SQLException {
    if (entry == null) {
      return Optional.of(new DecisionResult.NotFound());
    }
    var decided = decidedAbout(connection, entry);
    if (decided.isPresent()) {
      var isSame =
          decided.get().decision() == decision
              && (staying == null || staying.equals(entry.sameAs()));
      return Optional.of(
          isSame
              ? new DecisionResult.Done()
              : new DecisionResult.DecidedBefore(
                  decided.get().decision(), decided.get().staying()));
    }
    return DirectoryRows.isWaiting(connection, entry.id())
        ? Optional.empty()
        : Optional.of(new DecisionResult.NotFound());
  }

  /**
   * What looks like one that waits. For one that was merged, the one that stays. First come those
   * that could stay, so that nobody hides the right one behind many new entries.
   *
   * @param all of them, also those that aren't shown
   * @param waiting those of them that wait too
   */
  private record Similar(DirectoryEntry entry, List<DirectoryEntry> all, Set<UUID> waiting) {

    static Similar to(Connection connection, DirectoryEntry entry) throws SQLException {
      var found =
          Directory.standing(
                  connection,
                  DirectoryRows.similar(
                      connection,
                      new NewEntry(
                          entry.name(),
                          entry.suburb(),
                          entry.state(),
                          entry.phone(),
                          entry.listing(),
                          null),
                      DirectoryRows.likenessOf(connection, entry.id())))
              .stream()
              .filter(other -> !other.id().equals(entry.id()))
              .toList();
      var waiting =
          DirectoryRows.waitingOf(connection, found.stream().map(DirectoryEntry::id).toList());
      return new Similar(
          entry,
          found.stream()
              .sorted(
                  Comparator.comparing(
                      one -> one.isRejected() ? 2 : waiting.contains(one.id()) ? 1 : 0))
              .toList(),
          waiting);
    }

    private boolean isNormal(DirectoryEntry one) {
      return !one.isRejected() && !waiting.contains(one.id());
    }

    List<LookAlike> shown(Connection connection) throws SQLException {
      return compared(connection, entry, all.stream().limit(MOST).toList());
    }

    boolean more() {
      return all.size() > MOST;
    }

    /**
     * Whether the person must see another one first. Of those that could stay, that is each,
     * however many there are, or it can become a second entry for the same Old Practice. To reject
     * it does no such harm.
     */
    boolean hasOneBesides(Set<UUID> seen, EntryDecision decision) {
      return all.stream().limit(MOST).anyMatch(one -> !seen.contains(one.id()))
          || decision != EntryDecision.REJECTED
              && all.stream().anyMatch(one -> isNormal(one) && !seen.contains(one.id()));
    }

    /** With those first that are new for the person, so that each try shows what still lacks. */
    DecisionResult result(Connection connection, Set<UUID> seen) throws SQLException {
      var newFirst =
          all.stream()
              .sorted(Comparator.comparing(one -> !isNormal(one) || seen.contains(one.id())))
              .limit(MOST)
              .toList();
      return new DecisionResult.NewSimilar(compared(connection, entry, newFirst), more());
    }
  }

  private static List<LookAlike> compared(
      Connection connection, DirectoryEntry entry, List<DirectoryEntry> others)
      throws SQLException {
    var likeness = DirectoryRows.likenessOf(connection, entry.id());
    var waiting =
        DirectoryRows.waitingOf(connection, others.stream().map(DirectoryEntry::id).toList());
    var compared = new ArrayList<LookAlike>();
    for (var other : others) {
      compared.add(
          new LookAlike(
              other,
              other.phone().equals(entry.phone()),
              likeness.isLike(DirectoryRows.likenessOf(connection, other.id())),
              waiting.contains(other.id()),
              null));
    }
    return List.copyOf(compared);
  }

  /**
   * @param addedBy the practice, or null
   * @param confirmedBy the practice, or null
   * @param proof the call, or the change of the address, or null
   */
  private record Makers(UUID entry, UUID addedBy, UUID confirmedBy, UUID proof) {}

  /**
   * With who stands behind each that could stay. The lookup gives only IDs. Each practice is read
   * in a transaction of its own (AD-3).
   */
  private List<LookAlike> withBehind(List<LookAlike> found) {
    var normal = found.stream().filter(LookAlike::isNormal).map(one -> one.entry().id()).toList();
    if (normal.isEmpty()) {
      return found;
    }
    var makers = run(PracticeScope.PLATFORM, connection -> makers(connection, normal));
    var names = new HashMap<UUID, String>();
    var seenByPlatform = new HashSet<UUID>();
    makers.values().stream()
        .flatMap(one -> Stream.of(one.addedBy(), one.confirmedBy()))
        .filter(Objects::nonNull)
        .distinct()
        .forEach(practice -> {
          var proofs =
              makers.values().stream()
                  .filter(one -> practice.equals(one.confirmedBy()))
                  .map(Makers::proof)
                  .toList();
          run(
              PracticeScope.of(practice),
              connection -> {
                names.put(practice, Identities.standing(connection).now().name());
                seenByPlatform.addAll(seenByPlatform(connection, proofs));
                return null;
              });
        });
    return found.stream()
        .map(one -> {
          var who = makers.get(one.entry().id());
          return who == null
              ? one
              : one.with(
                  new LookAlike.Behind(
                      names.get(who.addedBy()),
                      names.get(who.confirmedBy()),
                      who.addedBy() != null && who.addedBy().equals(who.confirmedBy()),
                      who.proof() != null && seenByPlatform.contains(who.proof())));
        })
        .toList();
  }

  private static Map<UUID, Makers> makers(Connection connection, List<UUID> entries)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT found_id, found_added_by, found_confirmed_by, found_proof_id
            FROM transfers.who_is_behind(?)\
            """)) {
      question.setArray(1, connection.createArrayOf("uuid", entries.toArray()));
      try (var answer = question.executeQuery()) {
        var found = new HashMap<UUID, Makers>();
        while (answer.next()) {
          var entry = answer.getObject(1, UUID.class);
          found.put(
              entry,
              new Makers(
                  entry,
                  answer.getObject(2, UUID.class),
                  answer.getObject(3, UUID.class),
                  answer.getObject(4, UUID.class)));
        }
        return found;
      }
    }
  }

  /** Those of these calls and changes that the Super Admin decided too. */
  private static Set<UUID> seenByPlatform(Connection connection, List<UUID> proofs)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id FROM transfers.directory_call
              WHERE id = ANY (?) AND decided_by_platform IS NOT NULL
            UNION ALL SELECT id FROM transfers.address_change
              WHERE id = ANY (?) AND num_nonnulls(second_by_platform, platform_by) > 0\
            """)) {
      var ids = connection.createArrayOf("uuid", proofs.toArray());
      question.setArray(1, ids);
      question.setArray(2, ids);
      try (var answer = question.executeQuery()) {
        var found = new HashSet<UUID>();
        while (answer.next()) {
          found.add(answer.getObject(1, UUID.class));
        }
        return found;
      }
    }
  }

  /**
   * @param only one entry, or null for all
   */
  private static List<Found> find(Connection connection, UUID only, UUID after, int most)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT found_id, found_practice_id FROM transfers.list_waiting_entries(?, ?, ?)")) {
      question.setObject(1, only, Types.OTHER);
      question.setObject(2, after, Types.OTHER);
      question.setInt(3, most);
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<Found>();
        while (answer.next()) {
          found.add(new Found(answer.getObject(1, UUID.class), answer.getObject(2, UUID.class)));
        }
        return found;
      }
    }
  }

  private List<WaitingEntry> read(UUID practice, List<UUID> wanted) {
    return run(
        PracticeScope.of(practice),
        connection -> {
          var name = Identities.standing(connection).now().name();
          var entries = DirectoryRows.withIds(connection, wanted);
          var read = new ArrayList<WaitingEntry>();
          try (var question =
              connection.prepareStatement(
                  """
                  SELECT entry_id, added_by, added_at, unconfirmed_email
                  FROM transfers.directory_addition WHERE entry_id = ANY (?)\
                  """)) {
            question.setArray(1, connection.createArrayOf("uuid", wanted.toArray()));
            try (var answer = question.executeQuery()) {
              while (answer.next()) {
                var entry = entries.get(answer.getObject(1, UUID.class));
                var person = answer.getObject(2, UUID.class);
                read.add(
                    new WaitingEntry(
                        entry,
                        practice,
                        name,
                        Names.of(connection, List.of(person)).get(person),
                        answer.getObject(3, OffsetDateTime.class).toInstant(),
                        answer.getString(4),
                        Doubtful.is(entry.name(), entry.suburb()),
                        DirectoryRows.likenessOf(connection, entry.id()).hasTooManyWords()));
              }
            }
          }
          return read;
        });
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, "The Directory", work);
  }
}
