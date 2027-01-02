package com.filesacross.transfers.requests;

import com.filesacross.core.names.TypedName;
import com.filesacross.transfers.directory.Directory;
import com.filesacross.transfers.directory.Mistakes;
import com.filesacross.transfers.requests.FoundRequests.Found;
import com.filesacross.transfers.requests.RequestPage.Place;
import com.filesacross.transfers.requests.SearchQuestion.FoundPlace;
import com.filesacross.transfers.requests.SearchedWords.Fit;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Finds Requests by the name of the Patient, now or before, by the Old Practice, also under the
 * name that the Signed Form has for it or as its Patient wrote it, and by the Reference. Nothing
 * else is searched: neither notes nor dates of birth.
 *
 * <p>The database looks for whatever may fit, and {@link SearchedWords} decides. PostgreSQL alone
 * can't: with one wrong letter, "john" and "jahn" are no more alike for it than two other names.
 */
final class RequestSearch {

  /** One letter is in nearly every name. */
  private static final int FEWEST = 2;

  /** Nobody has more names, and each one makes the search slower. */
  private static final int MOST_WORDS = 12;

  /**
   * From 0 to 1, and low enough for every mistake that {@link SearchedWords} forgives. A word of
   * eight letters has nine groups of three with the spaces around it, and two pairs of letters that
   * changed places can leave only one of them: 1/9, as "mragaert" for "margaret".
   */
  private static final String PERHAPS_LIKE = "0.1";

  /**
   * So many of the words with a possible mistake are compared by the database, the longest ones
   * first. Comparing is slow, and {@link SearchedWords} looks at all of them anyway.
   */
  private static final int MOST_COMPARED = 2;

  /** More would need too much memory, and nobody reads so many. */
  static final int MOST_CANDIDATES = 10_000;

  /**
   * Everything of one practice only. The rules of the database say so already, and this says it
   * again (AD-3).
   */
  private static final String CANDIDATES =
      """
      SELECT r.id, r.status IN ('COMPLETE', 'CLOSED'), p.appointment_date, r.created_at,
        r.status_since, r.reference, names
      FROM transfers.request r
      JOIN transfers.signing_pack p ON p.id = r.pack_id AND p.practice_id = r.practice_id
      LEFT JOIN transfers.directory_entry e ON e.id = r.entry_id
      LEFT JOIN transfers.typed_recipient t ON (t.pack_id, t.id) = (r.pack_id, r.typed_id)
      LEFT JOIN transfers.directory_entry f ON f.id = r.named_as
      CROSS JOIN LATERAL (SELECT ' ' || p.name_words || '%1$s' || coalesce(p.previous_name_words, '')
        || '%1$s' || coalesce(e.name_words, t.name_words) || '%1$s' || coalesce(f.name_words, '')
        || ' ' AS names) n
      WHERE r.practice_id = core.current_practice()\
      """
          .formatted(SearchedWords.BETWEEN);

  private RequestSearch() {}

  /**
   * @param zone of the practice
   * @param askAgain how long to wait before asking the same again
   */
  static FoundRequests search(
      Connection connection,
      Instant now,
      ZoneId zone,
      LocalDate today,
      SearchQuestion question,
      Duration askAgain)
      throws SQLException {
    var text = TypedName.clean(question.text());
    var reference = References.beginning(text);
    if (TypedName.isTooLong(text)) {
      return FoundRequests.ofTooLong(askAgain);
    }
    var words = SearchedWords.of(Directory.wordsOf(connection, text));
    if (words.words().size() > MOST_WORDS) {
      return FoundRequests.ofTooLong(askAgain);
    }
    var hasOnlyStatuses = text.isEmpty() && !question.statuses().isEmpty();
    if (!hasOnlyStatuses && words.length() < FEWEST) {
      return new FoundRequests(List.of(), null, 0, true, false, false, askAgain);
    }
    var after = question.after();
    // An appointment that was coming when the list began is past at midnight.
    var day = after == null ? today : after.place().day();
    var candidates = candidates(connection, question, words, reference, day);
    if (candidates.isEmpty()) {
      return new FoundRequests(List.of(), null, 0, false, false, true, askAgain);
    }
    var all = candidates.get();
    all.sort(Comparator.comparing(Fitting::place, ORDER));
    var rest =
        after == null
            ? all
            : all.stream().filter(one -> ORDER.compare(one.place(), after) > 0).toList();
    var part = rest.subList(0, Math.min(rest.size(), question.rows()));
    var rows =
        RequestRows.withIds(connection, now, zone, today, part.stream().map(Fitting::id).toList());
    return new FoundRequests(
        part.stream()
            // It went away since the first question, or got a status that nobody chose.
            .filter(one -> isStillMeant(rows.get(one.id()), question.statuses()))
            .map(one ->
                new Found(
                    rows.get(one.id()),
                    one.place().rank() >= SearchedWords.SIMILAR,
                    one.isByPreviousName()))
            .toList(),
        rest.size() > part.size() ? part.getLast().place() : null,
        all.size(),
        false,
        false,
        false,
        askAgain);
  }

  /** One that fits, and where it stands among them. */
  private record Fitting(FoundPlace place, boolean isByPreviousName) {

    UUID id() {
      return place.place().id();
    }
  }

  private static boolean isStillMeant(ListedRequest row, Set<Status> statuses) {
    return row != null
        && (statuses.isEmpty() || (row.status() != null && statuses.contains(row.status())));
  }

  /** As PostgreSQL does it. Java takes the first bit of each half as a sign. */
  private static final Comparator<UUID> BY_ID =
      Comparator.comparing(UUID::getMostSignificantBits, Long::compareUnsigned)
          .thenComparing(UUID::getLeastSignificantBits, Long::compareUnsigned);

  /** The best ones first, and then as in the two lists: open ones before finished ones. */
  private static final Comparator<FoundPlace> ORDER =
      Comparator.comparingInt(FoundPlace::rank)
          .thenComparing(FoundPlace::isFinished)
          .thenComparing(
              one -> one.place().appointment(), Comparator.nullsLast(Comparator.naturalOrder()))
          .thenComparing((one, other) -> {
            var order = one.place().since().compareTo(other.place().since());
            order = order != 0 ? order : BY_ID.compare(one.place().id(), other.place().id());
            return one.isFinished() ? -order : order;
          });

  /** Nothing when there are too many. */
  private static Optional<List<Fitting>> candidates(
      Connection connection,
      SearchQuestion question,
      SearchedWords words,
      Optional<String> reference,
      LocalDate day)
      throws SQLException {
    // PostgreSQL would read the Requests of every practice when this one has many of them.
    try (var command =
        connection.prepareStatement("SELECT set_config('enable_seqscan', 'off', true)")) {
      command.execute();
    }
    var sql = new StringBuilder(CANDIDATES);
    var values = new ArrayList<String>();
    if (!question.statuses().isEmpty()) {
      sql.append(" AND r.status = ANY (?)");
    }
    if (!words.words().isEmpty()) {
      var fit = new ArrayList<String>();
      for (var word : wordsToAskFor(words)) {
        fit.add(perhaps(word, values));
      }
      sql.append(" AND ((").append(String.join(" AND ", fit)).append(")");
      reference.ifPresent(beginning -> {
        sql.append(" OR r.reference LIKE ?");
        values.add(beginning + "%");
      });
      sql.append(")");
    }
    sql.append(" LIMIT ").append(MOST_CANDIDATES + 1);
    try (var statement = connection.prepareStatement(sql.toString())) {
      var number = 1;
      if (!question.statuses().isEmpty()) {
        statement.setArray(
            number++,
            connection.createArrayOf(
                "text", question.statuses().stream().map(Enum::name).toArray()));
      }
      for (var value : values) {
        statement.setString(number++, value);
      }
      return read(statement, words, reference, day);
    }
  }

  /** All that need no comparing, and of the others only some. */
  private static List<String> wordsToAskFor(SearchedWords words) {
    var compared =
        words.words().stream()
            .filter(SearchedWords::canBeMisspelt)
            .sorted(Comparator.comparing(Mistakes::lengthOf).reversed())
            .limit(MOST_COMPARED)
            .toList();
    return words.words().stream()
        .filter(word -> !SearchedWords.canBeMisspelt(word) || compared.contains(word))
        .toList();
  }

  /** Letters and digits only, so that nothing in it has a meaning for LIKE. */
  private static String perhaps(String word, List<String> values) {
    if (!SearchedWords.isFoundAnywhere(word)) {
      values.add("% " + word + "%");
      return "names LIKE ?";
    }
    var fits = new StringBuilder("(names LIKE ?");
    values.add("%" + word + "%");
    if (SearchedWords.canBeTogether(word)) {
      fits.append(" OR replace(names, ' ', '') LIKE ?");
      values.add("%" + word + "%");
    }
    if (SearchedWords.canBeMisspelt(word)) {
      fits.append(" OR transfers.word_similarity(?, names) >= ").append(PERHAPS_LIKE);
      values.add(word);
    }
    return fits.append(")").toString();
  }

  private static Optional<List<Fitting>> read(
      PreparedStatement statement, SearchedWords words, Optional<String> reference, LocalDate day)
      throws SQLException {
    var found = new ArrayList<Fitting>();
    var candidates = 0;
    try (var answer = statement.executeQuery()) {
      while (answer.next()) {
        candidates++;
        if (candidates > MOST_CANDIDATES) {
          return Optional.empty();
        }
        var isMeant = reference.filter(answer.getString(6)::startsWith).isPresent();
        var fit =
            isMeant || words.words().isEmpty()
                ? Optional.of(Fit.WITHOUT_NAME)
                : words.fit(answer.getString(7));
        if (fit.isEmpty()) {
          continue;
        }
        var isFinished = answer.getBoolean(2);
        var appointment = answer.getObject(3, LocalDate.class);
        var isComing = !isFinished && appointment != null && !appointment.isBefore(day);
        found.add(
            new Fitting(
                new FoundPlace(
                    fit.get().rank(),
                    isFinished,
                    new Place(
                        day,
                        isComing ? appointment : null,
                        answer.getObject(isFinished ? 5 : 4, OffsetDateTime.class).toInstant(),
                        answer.getObject(1, UUID.class))),
                fit.get().isByPreviousName()));
      }
    }
    return Optional.of(found);
  }
}
