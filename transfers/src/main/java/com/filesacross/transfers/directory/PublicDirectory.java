package com.filesacross.transfers.directory;

import com.filesacross.core.details.AustralianState;
import com.filesacross.core.gate.Action;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.pages.PageSearches;
import com.filesacross.core.pages.PublicPages;
import jakarta.enterprise.context.ApplicationScoped;
import java.net.InetAddress;
import java.sql.Connection;
import java.sql.SQLException;
import java.text.Normalizer;
import java.util.List;
import java.util.Optional;

/**
 * The Old Practices that strangers can find from a public page (G-10): only those whose address was
 * confirmed once, and about which nobody must decide. It is a question of its own, and not the
 * search of Staff with something left out. It never looks at a phone number.
 */
@ApplicationScoped
public class PublicDirectory {

  /** In one answer. */
  public static final int MOST = 10;

  /** Words with fewer letters than this fit too many entries. */
  private static final int FEWEST_LETTERS = 3;

  private final PublicPages pages;
  private final PageSearches searches;

  public PublicDirectory(PublicPages pages, PageSearches searches) {
    this.pages = pages;
    this.searches = searches;
  }

  /** What became of a search. */
  public sealed interface Answer {

    /**
     * @param entries by name and then by suburb. Empty also when too little was typed
     * @param hasMore whether others fit too. These fit best
     */
    record Found(List<PublicEntry> entries, boolean hasMore) implements Answer {
      static final Found NOTHING = new Found(List.of(), false);
    }

    /** There were too many within the last hour. Nothing was looked for. */
    record TooMany() implements Answer {}
  }

  /**
   * Counted before anything is looked for, but not when no word has enough letters to find
   * anything.
   *
   * @param typed a part of the name, suburb or state, or null
   * @return nothing when the page isn't open in this browser any more, or can't be used
   */
  public Optional<Answer> search(
      PublicPages.Visit visit, String browser, String typed, InetAddress network) {
    return pages.withPlace(() -> searchInPlace(visit, browser, TypedName.clean(typed), network));
  }

  private Optional<Answer> searchInPlace(
      PublicPages.Visit visit, String browser, String text, InetAddress network) {
    if (TypedName.isTooLong(text) || !hasLongWord(text)) {
      return pages.use(visit, browser, Action.SEARCH_FROM_PUBLIC_PAGE, _ -> Answer.Found.NOTHING);
    }
    if (!searches.count(visit.id(), network, 1)) {
      return pages.use(visit, browser, Action.SEARCH_FROM_PUBLIC_PAGE, _ -> new Answer.TooMany());
    }
    return pages.use(
        visit,
        browser,
        Action.SEARCH_FROM_PUBLIC_PAGE,
        connection -> DirectoryRows.searchPublic(connection, text, MOST));
  }

  /**
   * Whether one word has enough letters. The page counts them in the same way, so that it asks only
   * then. Accents and apostrophes end no word, and digits neither, but they are no letters.
   */
  static boolean hasLongWord(String text) {
    var plain = Normalizer.normalize(text, Normalizer.Form.NFKD);
    var letters = 0;
    for (var place = 0;
        place < plain.length();
        place += Character.charCount(plain.codePointAt(place))) {
      var sign = plain.codePointAt(place);
      if (Character.isLetter(sign)) {
        letters++;
        if (letters == FEWEST_LETTERS) {
          return true;
        }
      } else if (!isInsideWord(sign)) {
        letters = 0;
      }
    }
    return false;
  }

  private static boolean isInsideWord(int sign) {
    return switch (Character.getType(sign)) {
      case Character.NON_SPACING_MARK,
          Character.COMBINING_SPACING_MARK,
          Character.ENCLOSING_MARK,
          Character.DECIMAL_DIGIT_NUMBER,
          Character.LETTER_NUMBER,
          Character.OTHER_NUMBER ->
          true;
      default -> "'\u2019`".indexOf(sign) >= 0;
    };
  }

  /**
   * What these three words name.
   *
   * @param isPublic whether a stranger could have chosen them in the search
   * @param entry only when exactly one has them. Otherwise nobody can tell which one is meant
   */
  public record Named(boolean isPublic, Optional<DirectoryEntry> entry) {}

  /** The three words exactly as the search gave them. */
  public static Named named(
      Connection connection, String name, String suburb, AustralianState state)
      throws SQLException {
    var found = DirectoryRows.publicOnes(connection, name, suburb, state);
    return new Named(
        !found.isEmpty(), found.size() == 1 ? Optional.of(found.getFirst()) : Optional.empty());
  }
}
