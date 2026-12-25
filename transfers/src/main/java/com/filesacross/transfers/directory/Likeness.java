package com.filesacross.transfers.directory;

import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Decides whether two entries can be the same practice, by the words of their name and suburb. The
 * state doesn't count.
 *
 * @param name the words that {@code transfers.words_of} makes of it
 * @param suburb the same
 */
record Likeness(List<String> name, List<String> suburb) {

  /** Few have more words that say which one is meant. A person looks at those that do. */
  private static final int MOST_WORDS = 6;

  private static final Set<String> SMALL = Set.of("the", "and", "of");

  /** Words that say little about which practice is meant. */
  private static final Set<String> USUAL =
      Set.of(
          "the",
          "and",
          "of",
          "dr",
          "drs",
          "doctor",
          "doctors",
          "gp",
          "gps",
          "medical",
          "medicine",
          "health",
          "healthcare",
          "family",
          "general",
          "practice",
          "practices",
          "clinic",
          "clinics",
          "centre",
          "center",
          "surgery",
          "rooms",
          "group",
          "care");

  /** What people add to a suburb, besides a postcode. */
  private static final Set<String> STATES =
      Set.of("nsw", "vic", "qld", "sa", "wa", "tas", "act", "nt");

  private static final Pattern DIGITS = Pattern.compile("[0-9]+");

  /** In shorter words, another letter mostly makes another word, such as "hill" and "hall". */
  private static final int LONG_ENOUGH_FOR_A_MISTAKE = 5;

  private static final int LONG_ENOUGH_FOR_TWO = 8;

  static Likeness of(String nameWords, String suburbWords) {
    return new Likeness(split(nameWords), split(suburbWords));
  }

  private static List<String> split(String words) {
    return Stream.of(words.split(" ")).filter(word -> !word.isEmpty()).distinct().toList();
  }

  static boolean isUsual(String word) {
    return USUAL.contains(word);
  }

  boolean hasTooManyWords() {
    return own(name, List.of()).size() > MOST_WORDS || place().size() > MOST_WORDS;
  }

  /** Whoever is like this one has a word like one of these in its name. */
  List<String> nameToFind() {
    // Without a word of its own besides the suburb, the usual ones decide.
    return toFind(own(name, place()).isEmpty() ? name : own(name, List.of()));
  }

  /** And one like one of these in its suburb. */
  List<String> suburbToFind() {
    return toFind(place());
  }

  /** Also as one word, for a name with spaces between its letters. */
  private static List<String> toFind(List<String> words) {
    return Stream.concat(words.stream().limit(MOST_WORDS), Stream.of(String.join("", words)))
        .distinct()
        .toList();
  }

  boolean isLike(Likeness other) {
    return isSamePlace(other) && hasNameLike(other);
  }

  private boolean isSamePlace(Likeness other) {
    return holdOneAnother(place(), other.place());
  }

  private List<String> place() {
    var words = without(suburb, word -> STATES.contains(word) || DIGITS.matcher(word).matches());
    return words.isEmpty() ? suburb : words;
  }

  private boolean hasNameLike(Likeness other) {
    if (String.join("", name).equals(String.join("", other.name))) {
      return true;
    }
    // Only what both suburbs have, because a suburb can also hold a word of the name.
    var shared = place().stream().filter(word -> hasLike(other.place(), word)).toList();
    var own = own(name, shared);
    var otherOwn = own(other.name, shared);
    if (!own.isEmpty() && !otherOwn.isEmpty()) {
      return holdOneAnother(own, otherOwn);
    }
    if (!own.isEmpty() || !otherOwn.isEmpty()) {
      return false;
    }
    // Such as "Nowra Medical Centre" and "Nowra Medical Clinic", but not "Nowra Family Practice".
    var rest = withoutSmall(name, shared);
    var otherRest = withoutSmall(other.name, shared);
    return rest.isEmpty()
        || otherRest.isEmpty()
        || rest.stream().anyMatch(word -> hasLike(otherRest, word));
  }

  private static List<String> own(List<String> words, List<String> shared) {
    return without(words, word -> isUsualOrNearly(word) || hasLike(shared, word));
  }

  private static List<String> withoutSmall(List<String> words, List<String> shared) {
    return without(words, word -> SMALL.contains(word) || hasLike(shared, word));
  }

  private static List<String> without(List<String> words, Predicate<String> left) {
    return words.stream().filter(left.negate()).toList();
  }

  private static boolean isUsualOrNearly(String word) {
    return isUsual(word) || USUAL.stream().anyMatch(usual -> isMisspelt(word, usual));
  }

  /** Whether one has every word of the other, or they differ only in their spaces. */
  private static boolean holdOneAnother(List<String> some, List<String> others) {
    return some.stream().allMatch(word -> hasLike(others, word))
        || others.stream().allMatch(word -> hasLike(some, word))
        || areAlike(String.join("", some), String.join("", others));
  }

  private static boolean hasLike(List<String> words, String word) {
    return words.stream().anyMatch(one -> areAlike(one, word));
  }

  /** Also when something was written to the end without a space. */
  private static boolean areAlike(String word, String other) {
    var shorter = word.length() < other.length() ? word : other;
    var longer = word.length() < other.length() ? other : word;
    return word.equals(other)
        || (shorter.length() >= LONG_ENOUGH_FOR_A_MISTAKE
            && !DIGITS.matcher(shorter).matches()
            && longer.startsWith(shorter))
        || isMisspelt(word, other);
  }

  private static boolean isMisspelt(String word, String other) {
    var longer = Math.max(word.length(), other.length());
    var shorter = Math.min(word.length(), other.length());
    if (longer < LONG_ENOUGH_FOR_A_MISTAKE
        || DIGITS.matcher(word).matches()
        || DIGITS.matcher(other).matches()) {
      return false;
    }
    var most = shorter >= LONG_ENOUGH_FOR_TWO ? 2 : 1;
    return longer - shorter <= most && mistakes(word, other) <= most;
  }

  /** Letters that are missing, added, different, or in the place of their neighbour. */
  private static int mistakes(String word, String other) {
    var beforeLast = new int[other.length() + 1];
    var last = new int[other.length() + 1];
    var now = new int[other.length() + 1];
    for (var j = 0; j <= other.length(); j++) {
      last[j] = j;
    }
    for (var i = 1; i <= word.length(); i++) {
      now[0] = i;
      for (var j = 1; j <= other.length(); j++) {
        var differs = word.charAt(i - 1) == other.charAt(j - 1) ? 0 : 1;
        now[j] = Math.min(Math.min(now[j - 1], last[j]) + 1, last[j - 1] + differs);
        if (i > 1
            && j > 1
            && word.charAt(i - 1) == other.charAt(j - 2)
            && word.charAt(i - 2) == other.charAt(j - 1)) {
          now[j] = Math.min(now[j], beforeLast[j - 2] + 1);
        }
      }
      var free = beforeLast;
      beforeLast = last;
      last = now;
      now = free;
    }
    return last[other.length()];
  }
}
