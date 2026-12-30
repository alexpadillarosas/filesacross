package com.filesacross.transfers.requests;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.names.Pasted;
import jakarta.enterprise.context.ApplicationScoped;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Makes the short codes by which people name a Request, such as 7KQ-4TX. They come by chance and
 * mean nothing. They are no secret.
 */
@ApplicationScoped
public class References {

  /**
   * None that look alike, such as 0 and O, or 5 and S, and no vowels, so that no word comes about.
   */
  private static final String SIGNS = "23456789CDFGHJKMNPQRTVWXY";

  private static final int LENGTH = 6;

  /** Every kind of dash. Those as wide as a Chinese character are plain by then. */
  private static final Pattern DASHES = Pattern.compile("[\\p{Pd}\u2212]");

  private static final Pattern WHOLE = Pattern.compile("[" + SIGNS + "]{" + LENGTH + "}");

  private static final Pattern BEGINNING =
      Pattern.compile("[" + SIGNS + "]{" + LENGTH / 2 + "," + LENGTH + "}");

  private final SecureRandom random = new SecureRandom();

  /** It can be in use already, which only the database knows. */
  public String next() {
    var signs = new StringBuilder();
    random.ints(LENGTH, 0, SIGNS.length()).forEach(place -> signs.append(SIGNS.charAt(place)));
    return withDash(signs.toString());
  }

  private static String withDash(String signs) {
    return signs.substring(0, LENGTH / 2) + "-" + signs.substring(LENGTH / 2);
  }

  /**
   * What somebody typed or pasted, as it is stored. Small letters, spaces, dashes and wide
   * characters don't matter. Nothing when it can't be a Reference: nobody guesses what was meant.
   * The page judges in the same way, in reference.ts.
   *
   * @param typed or null
   */
  public static Optional<String> read(String typed) {
    var signs = signsOf(typed);
    return WHOLE.matcher(signs).matches() ? Optional.of(withDash(signs)) : Optional.empty();
  }

  private static String signsOf(String typed) {
    return DASHES.matcher(Pasted.compact(typed)).replaceAll("").toUpperCase(Locale.ROOT);
  }

  /**
   * How every Reference begins that somebody typed at least three signs of. As {@link #read}, it
   * guesses nothing: another sign makes it another Reference.
   *
   * @param typed or null
   */
  static Optional<String> beginning(String typed) {
    var signs = signsOf(typed);
    if (!BEGINNING.matcher(signs).matches()) {
      return Optional.empty();
    }
    return Optional.of(signs.length() > LENGTH / 2 ? withDash(signs) : signs);
  }

  /** The Request that has a Reference, whatever became of it. */
  record Found(UUID request, PracticeScope scope) {}

  /** Before the practice is known. */
  static Optional<Found> find(Connection connection, String reference) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT found_id, found_practice_id FROM transfers.find_request(?)")) {
      question.setString(1, reference);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Found(
                    answer.getObject(1, UUID.class),
                    PracticeScope.of(answer.getObject(2, UUID.class))))
            : Optional.empty();
      }
    }
  }
}
