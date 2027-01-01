package com.filesacross.transfers.filecheck;

import java.text.Normalizer;

/**
 * Texts without what doesn't matter when names are compared: capitals, accents, signs and spaces.
 * The same rules as transfers.words_of in the database, and a test compares the two. Only some
 * signs for an apostrophe are letters there: names are stored as that function made them, so it
 * can't change any more.
 */
final class Words {

  /** Of one sign of a text: it isn't there at all. */
  static final int NOTHING = 0;

  /** As above: it ends a word. */
  static final int GAP = ' ';

  private Words() {}

  /** In small letters, with one space between two words. Empty when nothing is left. */
  static String of(String text) {
    var words = new StringBuilder();
    var isApart = false;
    for (var one : decomposed(text).codePoints().toArray()) {
      var what = what(one);
      if (what == GAP) {
        isApart = true;
      } else if (what != NOTHING) {
        if (isApart && !words.isEmpty()) {
          words.append(' ');
        }
        isApart = false;
        words.appendCodePoint(what);
      }
    }
    return words.toString();
  }

  /** Each letter without its accents, which follow it. One sign can become several. */
  static String decomposed(String text) {
    return Normalizer.normalize(text, Normalizer.Form.NFKD);
  }

  /**
   * What is left of one sign of a decomposed text.
   *
   * @return the small letter or the digit, or one of the two above
   */
  static int what(int sign) {
    if (sign >= 0x300 && sign <= 0x36f || isApostrophe(sign) || isUnseen(sign)) {
      return NOTHING;
    }
    var small = Character.toLowerCase(sign);
    return switch (small) {
      case 'ø' -> 'o';
      case 'đ' -> 'd';
      case 'ħ' -> 'h';
      case 'ı' -> 'i';
      case 'ł' -> 'l';
      case 'ŧ' -> 't';
      default -> Character.isAlphabetic(small) || small >= '0' && small <= '9' ? small : GAP;
    };
  }

  /** With those of Polynesian names and of other ways to write a language in our letters. */
  private static boolean isApostrophe(int sign) {
    return sign == '\''
        || sign == '`'
        || sign == 0x2018
        || sign == 0x2019
        || sign == 0x201b
        || sign == 0x2032
        || sign >= 0x2b9 && sign <= 0x2bf
        || sign == 0x2c8
        || sign == 0x2ca
        || sign == 0x2cb
        || sign == 0x2ee
        || sign == 0xa78b
        || sign == 0xa78c;
  }

  /** Something stands there, and the font of a page or whoever wrote a file didn't say what. */
  static boolean isUnknown(int sign) {
    return sign == 0xfffd || Character.getType(sign) == Character.PRIVATE_USE;
  }

  /** What nobody can see inside a word. As TypedName in the module core, which isn't here. */
  private static boolean isUnseen(int sign) {
    return Character.getType(sign) == Character.FORMAT
        || sign == 0x34f
        || sign == 0x115f
        || sign == 0x1160
        || sign == 0x17b4
        || sign == 0x17b5
        || sign >= 0x180b && sign <= 0x180f
        || sign == 0x2065
        || sign == 0x2800
        || sign == 0x3164
        || sign >= 0xfe00 && sign <= 0xfe0f
        || sign == 0xffa0
        || sign >= 0xfff0 && sign <= 0xfff8
        || sign >= 0xe0000 && sign <= 0xe0fff;
  }
}
