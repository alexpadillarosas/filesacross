package com.filesacross.transfers.directory;

/**
 * Counts how many mistakes lie between two words, for every search that forgives some. A letter
 * that Java keeps as two characters, such as in some Chinese names, is one letter.
 */
public final class Mistakes {

  private Mistakes() {}

  /** In letters. */
  public static int lengthOf(String word) {
    return word.codePointCount(0, word.length());
  }

  /** Letters that are missing, added, different, or in the place of their neighbour. */
  public static int between(String someWord, String otherWord) {
    var word = someWord.codePoints().toArray();
    var other = otherWord.codePoints().toArray();
    var beforeLast = new int[other.length + 1];
    var last = new int[other.length + 1];
    var now = new int[other.length + 1];
    for (var j = 0; j <= other.length; j++) {
      last[j] = j;
    }
    for (var i = 1; i <= word.length; i++) {
      now[0] = i;
      for (var j = 1; j <= other.length; j++) {
        var differs = word[i - 1] == other[j - 1] ? 0 : 1;
        now[j] = Math.min(Math.min(now[j - 1], last[j]) + 1, last[j - 1] + differs);
        if (i > 1 && j > 1 && word[i - 1] == other[j - 2] && word[i - 2] == other[j - 1]) {
          now[j] = Math.min(now[j], beforeLast[j - 2] + 1);
        }
      }
      var free = beforeLast;
      beforeLast = last;
      last = now;
      now = free;
    }
    return last[other.length];
  }
}
