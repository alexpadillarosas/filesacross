package com.filesacross.transfers.directory;

import com.filesacross.core.details.AustralianState;
import com.filesacross.core.names.TypedName;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/** The entries in the database, and how they are compared with what somebody typed. */
final class DirectoryRows {

  private static final String COLUMNS =
      "id, name, suburb, state, phone, listing,"
          + " (SELECT a.address FROM transfers.directory_address a"
          + " WHERE a.entry_id = directory_entry.id AND "
          + Addresses.IS_IN_USE
          + "), same_as, is_rejected";

  /**
   * SQL: whether somebody can choose it. One that waits for the Super Admin can be chosen and
   * signed for, but nothing is sent to it.
   */
  private static final String CAN_BE_CHOSEN = "same_as IS NULL AND NOT is_rejected";

  /**
   * SQL: whether a stranger may see it. Somebody phoned it once to confirm its address, and the
   * Super Admin has nothing to decide about it. Such an entry never changes again.
   */
  private static final String IS_PUBLIC =
      CAN_BE_CHOSEN
          + " AND NOT needs_approval AND EXISTS (SELECT FROM transfers.directory_address c"
          + " WHERE c.entry_id = directory_entry.id)";

  /** Fewer letters and digits than this fit too many entries. */
  private static final int FEWEST = 3;

  /** More make the search slower, and hardly better. */
  private static final int MOST_WORDS = 8;

  /** So much of a long word is enough. */
  private static final int LONGEST_WORD = 20;

  /**
   * How much of a word must be the same, from 0 to 1. Low enough for "medcal" and "norwa", and too
   * high for "city" and "clinic".
   */
  private static final String SAME_WORD = "0.3";

  /** Low enough for the mistakes that {@link Likeness} forgives, because that one decides. */
  private static final String PERHAPS_SAME_WORD = "0.2";

  private DirectoryRows() {}

  /**
   * For this transaction. PostgreSQL thinks that comparing words costs almost nothing, and would
   * compare every entry, which takes several times as long.
   */
  private static void useTheIndex(Connection connection, String sameWord) throws SQLException {
    set(connection, "enable_seqscan", "off");
    set(connection, "pg_trgm.word_similarity_threshold", sameWord);
  }

  private static void set(Connection connection, String setting, String value) throws SQLException {
    try (var command = connection.prepareStatement("SELECT set_config(?, ?, true)")) {
      command.setString(1, setting);
      command.setString(2, value);
      command.execute();
    }
  }

  /** As the table has it. */
  static String wordsOf(Connection connection, String typed) throws SQLException {
    try (var question = connection.prepareStatement("SELECT transfers.words_of(?)")) {
      question.setString(1, typed);
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getString(1);
      }
    }
  }

  /**
   * The entries that hold every word that was typed, or one like it, and the digits in their phone
   * number or name. Usual words such as "clinic" only decide which come first. Nothing decides that
   * isn't in the entry itself.
   *
   * @param typed on one line, with single spaces
   */
  static Directory.Found search(Connection connection, String typed, int most) throws SQLException {
    if (TypedName.isTooLong(typed) || TypedName.isTooLong(wordsOf(connection, typed))) {
      return Directory.Found.TOO_LONG;
    }
    var text = SearchText.of(typed);
    var rest = wordsOf(connection, text.rest());
    if (rest.replace(" ", "").codePoints().count() + text.digits() < FEWEST) {
      return Directory.Found.TOO_SHORT;
    }
    var single =
        Stream.of(rest.split(" "))
            .filter(word -> !word.isEmpty())
            .map(DirectoryRows::beginningOf)
            .distinct()
            // Those that say most come first, so that never only the usual ones are left.
            .sorted(Comparator.comparing(Likeness::isUsual))
            .limit(MOST_WORDS)
            .toList();
    var numbers = text.numbers().stream().limit(MOST_WORDS).toList();
    var own = single.stream().filter(word -> !Likeness.isUsual(word)).toList();
    var needed = own.isEmpty() && numbers.isEmpty() ? single : own;

    useTheIndex(connection, SAME_WORD);
    var where = new Part();
    for (var word : needed) {
      where.and(
          "(search_words LIKE ? OR ? OPERATOR(transfers.<%) search_words)", anywhere(word), word);
    }
    for (var number : numbers) {
      var parts = new Part();
      number.parts().forEach(part -> parts.and("search_words LIKE ?", anywhere(part)));
      parts.values.addFirst(anywhere(number.dialled()));
      where.and("(phone LIKE ? OR (" + parts.sql + "))", parts.values.toArray(String[]::new));
    }
    var order = new Part();
    var all = String.join(" ", single);
    // Of the numbers first, and then of the words, as many as possible exactly as they were typed.
    numbers.stream()
        .filter(number -> number.dialled().length() >= FEWEST)
        .forEach(number -> order.add(" + ", "(phone LIKE ?)::int", anywhere(number.dialled())));
    if (!single.isEmpty()) {
      var words = new Part();
      single.forEach(word -> words.add(" + ", "(search_words LIKE ?)::int", anywhere(word)));
      order.add(" DESC, ", words.sql.toString(), words.values.toArray(String[]::new));
    }
    order.add(
        " DESC, ",
        "transfers.word_similarity(?, search_words) DESC, transfers.similarity(?, name_words) DESC,"
            + " name_words, suburb_words, id",
        all,
        all);
    var found =
        read(
            connection,
            "WHERE "
                + CAN_BE_CHOSEN
                + " AND "
                + where.sql
                + " ORDER BY "
                + order.sql
                + " LIMIT "
                + (most + 1),
            Stream.concat(where.values.stream(), order.values.stream()).toList());
    return new Directory.Found(
        found.stream().limit(most).toList(), found.size() > most, false, false);
  }

  /**
   * The entries for strangers: those that hold every word that was typed, or one like it. The ones
   * that fit best are chosen, and then shown by name and suburb. Two with the same words are one
   * line, because nobody could tell them apart.
   *
   * @param typed on one line, with single spaces. It has a letter
   */
  static PublicDirectory.Answer.Found searchPublic(Connection connection, String typed, int most)
      throws SQLException {
    var all = wordsOf(connection, typed);
    var single =
        Stream.of(all.split(" "))
            .filter(word -> !word.isEmpty())
            .map(DirectoryRows::beginningOf)
            .distinct()
            .sorted(Comparator.comparing(DirectoryRows::isShort).thenComparing(Likeness::isUsual))
            .limit(MOST_WORDS)
            .toList();
    // The index can't find a shorter one, so those only say what comes first.
    var longer = single.stream().filter(word -> !isShort(word)).toList();
    var own = longer.stream().filter(word -> !Likeness.isUsual(word)).toList();
    var needed = own.isEmpty() ? longer : own;
    if (needed.isEmpty()) {
      return PublicDirectory.Answer.Found.NOTHING;
    }
    useTheIndex(connection, SAME_WORD);
    var order = new Part();
    single.forEach(word -> order.add(" + ", "(search_words LIKE ?)::int", anywhere(word)));
    var where = new Part();
    for (var word : needed) {
      where.and(
          "(search_words LIKE ? OR ? OPERATOR(transfers.<%) search_words)", anywhere(word), word);
    }
    var values = new ArrayList<>(order.values);
    values.add(String.join(" ", single));
    values.addAll(where.values);
    try (var question =
        connection.prepareStatement(
            "SELECT name, suburb, state, found FROM (SELECT name, suburb, state,"
                + " count(*) OVER () AS found, max("
                + order.sql
                + ") AS exact, max(transfers.word_similarity(?, search_words)) AS alike"
                + " FROM transfers.directory_entry WHERE "
                + IS_PUBLIC
                + " AND "
                + where.sql
                + " GROUP BY name, suburb, state"
                + " ORDER BY exact DESC, alike DESC, name, suburb, state LIMIT "
                + most
                + ") AS best ORDER BY transfers.words_of(name), transfers.words_of(suburb), name,"
                + " suburb, state")) {
      fill(question, values);
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<PublicEntry>();
        var hasMore = false;
        while (answer.next()) {
          hasMore = answer.getLong(4) > most;
          found.add(
              new PublicEntry(
                  answer.getString(1),
                  answer.getString(2),
                  AustralianState.valueOf(answer.getString(3))));
        }
        return new PublicDirectory.Answer.Found(List.copyOf(found), hasMore);
      }
    }
  }

  private static boolean isShort(String word) {
    return word.codePointCount(0, word.length()) < FEWEST;
  }

  /** Those of them with exactly these three words. */
  static List<DirectoryEntry> publicOnes(
      Connection connection, String name, String suburb, AustralianState state)
      throws SQLException {
    useTheIndex(connection, SAME_WORD);
    return read(
        connection,
        // The first one is for the index, and the others decide.
        "WHERE search_words LIKE ? AND name = ? AND suburb = ? AND state = ? AND "
            + IS_PUBLIC
            + " ORDER BY id LIMIT 2",
        List.of(
            anywhere(wordsOf(connection, name + " " + suburb + " " + state.name())),
            name,
            suburb,
            state.name()));
  }

  /** Letters and digits only, so that nothing in it has a meaning for LIKE. */
  private static String anywhere(String word) {
    return "%" + word + "%";
  }

  private static String beginningOf(String word) {
    return word.codePointCount(0, word.length()) <= LONGEST_WORD
        ? word
        : word.substring(0, word.offsetByCodePoints(0, LONGEST_WORD));
  }

  /** A part of a statement, with the values for its question marks. */
  private static final class Part {
    private final StringBuilder sql = new StringBuilder();
    private final List<String> values = new ArrayList<>();

    void and(String more, String... with) {
      add(" AND ", more, with);
    }

    void or(String more, String... with) {
      add(" OR ", more, with);
    }

    private void add(String between, String more, String... with) {
      sql.append(sql.isEmpty() ? "" : between).append(more);
      values.addAll(List.of(with));
    }
  }

  /**
   * The entries that can be the same practice: with the same phone number, or with a name like it
   * in a suburb like it. Those with the same phone number come first.
   */
  static List<DirectoryEntry> similar(Connection connection, NewEntry entry, Likeness likeness)
      throws SQLException {
    useTheIndex(connection, PERHAPS_SAME_WORD);
    var name = new Part();
    likeness.nameToFind().forEach(word -> name.or("? OPERATOR(transfers.<%) name_words", word));
    var suburb = new Part();
    likeness
        .suburbToFind()
        .forEach(word -> suburb.or("? OPERATOR(transfers.<%) suburb_words", word));
    var values = new ArrayList<String>();
    values.add(entry.phone());
    values.addAll(name.values);
    values.addAll(suburb.values);
    values.add(entry.phone());
    values.add(entry.name());
    var found = new ArrayList<DirectoryEntry>();
    try (var question =
        connection.prepareStatement(
            "SELECT "
                + COLUMNS
                + ", name_words, suburb_words FROM transfers.directory_entry WHERE phone = ? OR (("
                + name.sql
                + ") AND ("
                + suburb.sql
                + ")) ORDER BY phone = ? DESC,"
                + " transfers.similarity(name_words, transfers.words_of(?)) DESC, name_words, id")) {
      fill(question, values);
      try (var answer = question.executeQuery()) {
        while (answer.next()) {
          var one = entryIn(answer);
          if (one.phone().equals(entry.phone())
              || likeness.isLike(Likeness.of(answer.getString(10), answer.getString(11)))) {
            found.add(one);
          }
        }
      }
    }
    return List.copyOf(found);
  }

  static void add(Connection connection, UUID id, NewEntry entry, boolean needsApproval)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing,
              needs_approval)
            VALUES (?, ?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, id);
      change.setString(2, entry.name());
      change.setString(3, entry.suburb());
      change.setString(4, entry.state().name());
      change.setString(5, entry.phone());
      change.setString(6, entry.listing());
      change.setBoolean(7, needsApproval);
      change.executeUpdate();
    }
  }

  /** The words of a saved entry, to find what looks like it. */
  static Likeness likenessOf(Connection connection, UUID entry) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT name_words, suburb_words FROM transfers.directory_entry WHERE id = ?")) {
      question.setObject(1, entry);
      try (var answer = question.executeQuery()) {
        answer.next();
        return Likeness.of(answer.getString(1), answer.getString(2));
      }
    }
  }

  /**
   * Whether this entry waits for the Super Admin. Whoever wants it to stay so takes {@link
   * Addresses#hold}.
   */
  static boolean isWaiting(Connection connection, UUID entry) throws SQLException {
    return isTrue(
        connection,
        """
        SELECT needs_approval AND same_as IS NULL AND NOT is_rejected
        FROM transfers.directory_entry WHERE id = ?\
        """,
        entry);
  }

  /** Those of them that wait, as above. */
  static Set<UUID> waitingOf(Connection connection, Collection<UUID> ids) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id FROM transfers.directory_entry
            WHERE id = ANY (?) AND needs_approval AND same_as IS NULL AND NOT is_rejected\
            """)) {
      question.setArray(1, connection.createArrayOf("uuid", ids.toArray()));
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
   * Whether it was ever used for more than to prepare and sign: it has an address, or something was
   * sent to it, by any practice. Only for the Super Admin.
   */
  static boolean wasUsed(Connection connection, UUID entry) throws SQLException {
    return isTrue(
        connection,
        """
        SELECT transfers.was_sent_to(e.id) OR EXISTS (
          SELECT FROM transfers.directory_address a WHERE a.entry_id = e.id)
        FROM transfers.directory_entry e WHERE e.id = ?\
        """,
        entry);
  }

  private static boolean isTrue(Connection connection, String sql, UUID entry) throws SQLException {
    try (var question = connection.prepareStatement(sql)) {
      question.setObject(1, entry);
      try (var answer = question.executeQuery()) {
        return answer.next() && answer.getBoolean(1);
      }
    }
  }

  /**
   * The decision of the Super Admin, once. The database refuses a second one, and every other
   * change of an entry.
   *
   * @param staying only for {@link EntryDecision#SAME}
   */
  static void decide(Connection connection, UUID entry, EntryDecision decision, UUID staying)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            switch (decision) {
              case DIFFERENT ->
                  "UPDATE transfers.directory_entry SET needs_approval = false WHERE id = ?";
              case SAME -> "UPDATE transfers.directory_entry SET same_as = ? WHERE id = ?";
              case REJECTED ->
                  "UPDATE transfers.directory_entry SET is_rejected = true WHERE id = ?";
            })) {
      if (decision == EntryDecision.SAME) {
        change.setObject(1, staying);
        change.setObject(2, entry);
      } else {
        change.setObject(1, entry);
      }
      if (change.executeUpdate() != 1) {
        throw new IllegalStateException("The decision about an entry wasn't saved");
      }
    }
  }

  static Map<UUID, DirectoryEntry> withIds(Connection connection, Collection<UUID> ids)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT " + COLUMNS + " FROM transfers.directory_entry WHERE id = ANY (?)")) {
      question.setArray(1, connection.createArrayOf("uuid", ids.toArray()));
      try (var answer = question.executeQuery()) {
        var found = new HashMap<UUID, DirectoryEntry>();
        while (answer.next()) {
          var entry = entryIn(answer);
          found.put(entry.id(), entry);
        }
        return found;
      }
    }
  }

  private static List<DirectoryEntry> read(Connection connection, String which, List<String> values)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT " + COLUMNS + " FROM transfers.directory_entry " + which)) {
      fill(question, values);
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<DirectoryEntry>();
        while (answer.next()) {
          found.add(entryIn(answer));
        }
        return List.copyOf(found);
      }
    }
  }

  private static void fill(PreparedStatement question, List<String> values) throws SQLException {
    for (var i = 0; i < values.size(); i++) {
      question.setString(i + 1, values.get(i));
    }
  }

  private static DirectoryEntry entryIn(ResultSet answer) throws SQLException {
    return new DirectoryEntry(
        answer.getObject(1, UUID.class),
        answer.getString(2),
        answer.getString(3),
        AustralianState.valueOf(answer.getString(4)),
        answer.getString(5),
        answer.getString(6),
        answer.getString(7),
        answer.getObject(8, UUID.class),
        answer.getBoolean(9));
  }
}
