package com.filesacross.transfers.filecheck;

import java.lang.Character.UnicodeScript;
import java.util.Arrays;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * The name of a person, to compare it with another one. The order of its words doesn't matter, nor
 * whether neighbours are written together. Similar spelling isn't the same.
 */
final class PersonName {

  /** More aren't put in order. Then only the same order is the same name. */
  static final int MOST_WORDS = 8;

  /** Shorter ones, as an initial, say too little. */
  private static final int SHORTEST = 2;

  private final List<String> words;
  private final Set<UnicodeScript> alphabets;
  private final int parts;

  private PersonName(List<String> words, Set<UnicodeScript> alphabets, int parts) {
    this.words = words;
    this.alphabets = alphabets;
    this.parts = parts;
  }

  static PersonName of(String text) {
    var tidy = Words.of(text);
    var alphabets = EnumSet.noneOf(UnicodeScript.class);
    tidy.codePoints()
        .mapToObj(UnicodeScript::of)
        .filter(one -> one != UnicodeScript.COMMON && one != UnicodeScript.INHERITED)
        .forEach(alphabets::add);
    // Apart only by a hyphen, two words can be one surname.
    var parts =
        (int)
            Arrays.stream(Words.decomposed(text).split("\\s", -1))
                .filter(part -> !Words.of(part).isEmpty())
                .count();
    return new PersonName(tidy.isEmpty() ? List.of() : List.of(tidy.split(" ")), alphabets, parts);
  }

  /** An empty text would be found everywhere, so such a name is never the same as anything. */
  boolean isEmpty() {
    return words.isEmpty();
  }

  List<String> words() {
    return words;
  }

  /** How many pieces it has with a space between them. */
  int parts() {
    return parts;
  }

  int letters() {
    return words.stream().mapToInt(word -> word.codePointCount(0, word.length())).sum();
  }

  private boolean isTooLong() {
    return words.size() > MOST_WORDS;
  }

  boolean isSame(PersonName other) {
    if (isEmpty() || other.isEmpty()) {
      return false;
    }
    return isTooLong() || other.isTooLong()
        ? words.equals(other.words)
        : new Fitting(words, other.words, false).isPossible(0, 0);
  }

  /**
   * Whether the other one can be the same person with more of its name: every word of this one is
   * there, or begins with the initial that is here. What can't be told is a yes.
   */
  boolean isPartOf(PersonName other) {
    return isEmpty()
        || isTooLong()
        || other.isTooLong()
        || new Fitting(words, other.words, true).isPossible(0, 0);
  }

  /**
   * Whether a word is the same in both, however one of them writes it: "Anne-Marie", "Annemarie".
   */
  boolean sharesWord(PersonName other) {
    return isInPieces(other) || other.isInPieces(this);
  }

  /** Whether neighbours here are together one whole word there. */
  private boolean isInPieces(PersonName other) {
    for (var from = 0; from < words.size(); from++) {
      var together = new StringBuilder();
      for (var at = from; at < Math.min(words.size(), from + MOST_WORDS); at++) {
        together.append(words.get(at));
        if (together.codePointCount(0, together.length()) >= SHORTEST
            && other.words.contains(together.toString())) {
          return true;
        }
      }
    }
    return false;
  }

  /** Whether a word of one name begins with an initial of the other: "J Smyth", "John Smith". */
  boolean sharesInitial(PersonName other) {
    return hasInitialOf(other) || other.hasInitialOf(this);
  }

  private boolean hasInitialOf(PersonName other) {
    return words.stream()
        .filter(word -> !isLong(word))
        .anyMatch(
            word -> other.words.stream().anyMatch(one -> isLong(one) && one.startsWith(word)));
  }

  /**
   * Whether it is certain that two names without a common word are different. Not with other
   * alphabets, where the same name looks different, and not with initials alone.
   */
  boolean canBeTold(PersonName other) {
    return !isTooLong()
        && !other.isTooLong()
        && !alphabets.isEmpty()
        && alphabets.equals(other.alphabets)
        && hasWord()
        && other.hasWord();
  }

  private boolean hasWord() {
    return words.stream().anyMatch(PersonName::isLong);
  }

  private static boolean isLong(String word) {
    return word.codePointCount(0, word.length()) >= SHORTEST;
  }

  /** Never the name, because this can get into a log. */
  @Override
  public String toString() {
    return "PersonName";
  }

  /** Puts the words of two names side by side. Each pair of sets of words is tried once. */
  private static final class Fitting {

    private final List<String> ones;
    private final List<String> others;

    /** Whether the others can have more words, and initials count. */
    private final boolean isPart;

    private final BitSet tried = new BitSet();

    Fitting(List<String> ones, List<String> others, boolean isPart) {
      this.ones = ones;
      this.others = others;
      this.isPart = isPart;
    }

    /** The first unused word must be somewhere, alone or together with its neighbours. */
    boolean isPossible(int used, int usedOthers) {
      var first = Integer.numberOfTrailingZeros(~used);
      if (first >= ones.size()) {
        return isPart || usedOthers == (1 << others.size()) - 1;
      }
      var place = used << MOST_WORDS | usedOthers;
      if (tried.get(place)) {
        return false;
      }
      tried.set(place);
      for (var at = 0; at < others.size(); at++) {
        if (isOneWord(first, used, at, usedOthers)
            || isSeveral(ones, first, used, others.get(at), at, usedOthers)) {
          return true;
        }
      }
      return false;
    }

    /** The word is one there, or several neighbours. */
    private boolean isOneWord(int first, int used, int at, int usedOthers) {
      var word = ones.get(first);
      var together = new StringBuilder();
      var taken = usedOthers;
      for (var to = at; to < others.size() && (usedOthers & 1 << to) == 0; to++) {
        together.append(others.get(to));
        taken |= 1 << to;
        var isSame =
            together.toString().equals(word)
                || isPart && to == at && isInitial(word, others.get(to));
        if (isSame && isPossible(used | 1 << first, taken)) {
          return true;
        }
      }
      return false;
    }

    /** Several neighbours are the one word there. */
    private boolean isSeveral(
        List<String> words, int first, int used, String word, int at, int usedOthers) {
      if ((usedOthers & 1 << at) != 0) {
        return false;
      }
      var together = new StringBuilder(words.get(first));
      var taken = used | 1 << first;
      for (var to = first + 1; to < words.size() && (used & 1 << to) == 0; to++) {
        together.append(words.get(to));
        taken |= 1 << to;
        if (together.toString().equals(word) && isPossible(taken, usedOthers | 1 << at)) {
          return true;
        }
      }
      return false;
    }

    private static boolean isInitial(String one, String other) {
      return one.codePointCount(0, one.length()) == 1 && other.startsWith(one)
          || other.codePointCount(0, other.length()) == 1 && one.startsWith(other);
    }
  }
}
