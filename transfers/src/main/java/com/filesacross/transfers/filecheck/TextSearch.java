package com.filesacross.transfers.filecheck;

import java.util.BitSet;
import java.util.List;

/**
 * Looks for a person in the text of one page: the whole name, and close to it the date of birth.
 * Apart from each other they say little, because a letter can name several people.
 */
final class TextSearch {

  /** So many letters can stand between the two (D-108, open). */
  static final int FARTHEST = 300;

  /** A name with less is found by chance, or is only a surname. */
  private static final int FEWEST_PARTS = 2;

  private static final int FEWEST_LETTERS = 4;

  private final Wanted wanted;
  private final List<PersonName> names;

  TextSearch(Wanted wanted) {
    this.wanted = wanted;
    this.names =
        wanted.whole().stream()
            .filter(name -> name.parts() >= FEWEST_PARTS && name.letters() >= FEWEST_LETTERS)
            .toList();
  }

  /** Whether any text could be enough. */
  boolean canFind() {
    return !names.isEmpty();
  }

  boolean isIn(String page) {
    var text = small(Words.decomposed(page));
    var dates = WrittenDates.in(text, wanted.birth());
    return !dates.isEmpty() && new Letters(text).haveNameNear(names, dates);
  }

  static boolean hasLetters(String page) {
    return page.codePoints().anyMatch(Character::isLetter);
  }

  static boolean isDash(char one) {
    return one == '-' || Character.getType(one) == Character.DASH_PUNCTUATION || one == 0x2212;
  }

  private static String small(String text) {
    var small = new StringBuilder(text.length());
    text.codePoints().map(Character::toLowerCase).forEach(small::appendCodePoint);
    return small.toString();
  }

  /**
   * Only the letters and digits of a page. Programs write a name with spaces in it, or over two
   * lines, so only where it begins and ends must be the edge of a word.
   */
  private static final class Letters {

    private final StringBuilder all = new StringBuilder();

    /** The places before which something else stands, and those where that is a hyphen. */
    private final BitSet edges = new BitSet();

    private final BitSet hyphens = new BitSet();

    /** For each place in the text, how many letters stand before it. */
    private final int[] before;

    Letters(String text) {
      before = new int[text.length() + 1];
      edges.set(0);
      for (var at = 0; at < text.length(); ) {
        var sign = text.codePointAt(at);
        var next = at + Character.charCount(sign);
        before[at] = all.length();
        before[next - 1] = all.length();
        // In the middle of a word it must not look like its end. No name has such a letter.
        var what = Words.isUnknown(sign) ? sign : Words.what(sign);
        if (what == Words.GAP) {
          edges.set(all.length());
          if (isDash((char) sign)
              && Character.isBmpCodePoint(sign)
              && touchesWord(text, at, next)) {
            hyphens.set(all.length());
          }
        } else if (what != Words.NOTHING) {
          all.appendCodePoint(what);
        }
        at = next;
      }
      before[text.length()] = all.length();
      edges.set(all.length());
      // Nothing is behind the last one that it could belong to.
      hyphens.clear(all.length());
    }

    /** With a space on both sides it is a dash, which keeps two things apart. */
    private static boolean touchesWord(String text, int at, int next) {
      return at > 0 && Character.isLetterOrDigit(text.codePointBefore(at))
          || next < text.length() && Character.isLetterOrDigit(text.codePointAt(next));
    }

    boolean haveNameNear(List<PersonName> names, List<WrittenDates.Place> dates) {
      for (var at = edges.nextSetBit(0); at >= 0; at = edges.nextSetBit(at + 1)) {
        if (!hyphens.get(at)) {
          for (var name : names) {
            var end = endOf(name, at);
            if (end >= 0 && isNear(at, end, dates)) {
              return true;
            }
          }
        }
      }
      return false;
    }

    /** Where the whole name ends that begins here, or -1. */
    private int endOf(PersonName name, int start) {
      var words = name.words();
      if (words.size() > PersonName.MOST_WORDS) {
        var together = String.join("", words);
        return isAt(together, start) && isEdge(start + together.length())
            ? start + together.length()
            : -1;
      }
      return endOf(words, start, 0, new BitSet());
    }

    /** What was used says how far it is, so each set of words is tried once. */
    private int endOf(List<String> words, int at, int used, BitSet tried) {
      if (used == (1 << words.size()) - 1) {
        return isEdge(at) ? at : -1;
      }
      if (tried.get(used)) {
        return -1;
      }
      tried.set(used);
      for (var next = 0; next < words.size(); next++) {
        var word = words.get(next);
        if ((used & 1 << next) == 0 && isAt(word, at)) {
          var end = endOf(words, at + word.length(), used | 1 << next, tried);
          if (end >= 0) {
            return end;
          }
        }
      }
      return -1;
    }

    private boolean isAt(String word, int place) {
      if (place + word.length() > all.length()) {
        return false;
      }
      for (var at = 0; at < word.length(); at++) {
        if (all.charAt(place + at) != word.charAt(at)) {
          return false;
        }
      }
      return true;
    }

    private boolean isEdge(int place) {
      return edges.get(place) && !hyphens.get(place);
    }

    /** The first date that doesn't end too long before the name is the nearest one that counts. */
    private boolean isNear(int start, int end, List<WrittenDates.Place> dates) {
      var low = 0;
      var high = dates.size();
      while (low < high) {
        var middle = (low + high) >>> 1;
        if (before[dates.get(middle).end()] < start - FARTHEST) {
          low = middle + 1;
        } else {
          high = middle;
        }
      }
      return low < dates.size() && before[dates.get(low).start()] <= end + FARTHEST;
    }
  }
}
