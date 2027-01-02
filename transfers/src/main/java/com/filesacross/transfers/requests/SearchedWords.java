package com.filesacross.transfers.requests;

import com.filesacross.transfers.directory.Mistakes;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * The words that somebody typed, and how well the names of a Request fit them. Each word must fit,
 * whatever their order is, and each can be in another one of the names.
 *
 * @param words as {@code transfers.words_of} makes them, each one once
 */
record SearchedWords(List<String> words) {

  /** Fits without any difference: each word is there as a whole. */
  static final int WHOLE = 0;

  /** Each word is at least a part of one, or of some that were written together. */
  static final int PART = 1;

  /** From here on, a word is only like one. Each mistake adds one. */
  static final int SIMILAR = 2;

  private static final int NONE = Integer.MAX_VALUE;

  /** The place of that name among the names. */
  private static final int PREVIOUS = 1;

  /** What stands between the names, so that no word can lie in two of them. */
  static final String BETWEEN = " | ";

  /** Shorter ones are in nearly every name, so they count only where a word begins. */
  private static final int ANYWHERE = 3;

  /** In shorter words, another letter mostly makes another name. */
  private static final int LONG_ENOUGH_FOR_A_MISTAKE = 4;

  private static final int LONG_ENOUGH_FOR_TWO = 8;

  private static final int LONG_ENOUGH_TOGETHER = 4;

  private static final Pattern DIGIT = Pattern.compile("\\p{N}");

  static SearchedWords of(String words) {
    return new SearchedWords(split(words).distinct().toList());
  }

  private static Stream<String> split(String words) {
    return Stream.of(words.split(" ")).filter(word -> !word.isEmpty());
  }

  /** Letters and digits of all words. */
  long length() {
    return words.stream().mapToLong(Mistakes::lengthOf).sum();
  }

  static boolean isFoundAnywhere(String word) {
    return Mistakes.lengthOf(word) >= ANYWHERE;
  }

  /** A number with another digit is another number. */
  static boolean canBeMisspelt(String word) {
    return Mistakes.lengthOf(word) >= LONG_ENOUGH_FOR_A_MISTAKE && !DIGIT.matcher(word).find();
  }

  /** Such as "annemarie" for "Anne-Marie". Shorter ones would fit too many names. */
  static boolean canBeTogether(String word) {
    return Mistakes.lengthOf(word) >= LONG_ENOUGH_TOGETHER;
  }

  /**
   * How well a Request fits.
   *
   * @param rank from {@link #WHOLE} on. The smaller, the better
   * @param isByPreviousName whether one of the words fits the previous name of the Patient better
   *     than anything else, so that the name on the Request is another one than was typed
   */
  record Fit(int rank, boolean isByPreviousName) {

    /** By its Reference or its status, and not by a name. */
    static final Fit WITHOUT_NAME = new Fit(WHOLE, false);
  }

  /**
   * How well they fit, or nothing when they don't.
   *
   * @param names the words of the name now, of the one before and of the Old Practice, with {@link
   *     #BETWEEN} between them, also when one is missing
   */
  Optional<Fit> fit(String names) {
    var each = Stream.of(names.split("[|]", -1)).map(Name::of).toList();
    var isWhole = true;
    var isSimilar = false;
    var isByPreviousName = false;
    var mistakes = 0;
    for (var word : words) {
      var ranks = each.stream().mapToInt(name -> rankIn(name, word)).toArray();
      var best = IntStream.of(ranks).min().orElse(NONE);
      if (best == NONE) {
        return Optional.empty();
      }
      isWhole &= best == WHOLE;
      if (best >= SIMILAR) {
        isSimilar = true;
        mistakes += best - SIMILAR;
      }
      isByPreviousName |= isOnlyIn(PREVIOUS, ranks);
    }
    var rank = isSimilar ? SIMILAR + mistakes : isWhole ? WHOLE : PART;
    return Optional.of(new Fit(rank, isByPreviousName));
  }

  /** Whether the others don't have the word, or have only one like it when this one has itself. */
  private static boolean isOnlyIn(int one, int[] ranks) {
    var isExact = ranks[one] < SIMILAR;
    return ranks[one] != NONE
        && IntStream.range(0, ranks.length)
            .filter(other -> other != one)
            .allMatch(other -> ranks[other] == NONE || (isExact && ranks[other] >= SIMILAR));
  }

  /**
   * One of the names, taken apart once for all the words.
   *
   * @param text with a space on both sides of each word
   * @param together without any spaces
   * @param starts where the words begin in {@code together}
   * @param misspellable the words that can be meant by one with a mistake
   */
  private record Name(
      String text, String together, List<Integer> starts, List<String> misspellable) {

    static Name of(String name) {
      var words = split(name).toList();
      var together = new StringBuilder();
      var starts = new ArrayList<Integer>();
      for (var word : words) {
        starts.add(together.length());
        together.append(word);
      }
      return new Name(
          " " + String.join(" ", words) + " ",
          together.toString(),
          starts,
          words.stream().filter(SearchedWords::canBeMisspelt).toList());
    }

    /** Only from where a word begins: "nash" isn't in "Joan Ashby". */
    boolean beginsTogether(String word) {
      return starts.stream().anyMatch(start -> together.startsWith(word, start));
    }
  }

  /** As the rank of a whole search, for one word in one name. */
  private static int rankIn(Name name, String word) {
    if (name.text.contains(" " + word + " ")) {
      return WHOLE;
    }
    if (name.text.contains(isFoundAnywhere(word) ? word : " " + word)
        || (canBeTogether(word) && name.beginsTogether(word))) {
      return PART;
    }
    return canBeMisspelt(word) ? SIMILAR + fewestMistakes(name, word) : NONE;
  }

  private static int fewestMistakes(Name name, String word) {
    return name.misspellable.stream()
        .filter(one ->
            Math.abs(Mistakes.lengthOf(one) - Mistakes.lengthOf(word)) <= mostMistakes(word, one))
        .mapToInt(one -> {
          var mistakes = Mistakes.between(word, one);
          return mistakes <= mostMistakes(word, one) ? mistakes : NONE - SIMILAR;
        })
        .min()
        .orElse(NONE - SIMILAR);
  }

  private static int mostMistakes(String word, String other) {
    return Math.min(Mistakes.lengthOf(word), Mistakes.lengthOf(other)) >= LONG_ENOUGH_FOR_TWO
        ? 2
        : 1;
  }
}
