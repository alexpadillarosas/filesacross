package com.filesacross.core.names;

import java.util.ArrayList;

/** The one way to tidy up a text of several lines that somebody typed. */
public final class TypedText {

  private static final int NON_JOINER = 0x200C;
  private static final int JOINER = 0x200D;

  private TypedText() {}

  /**
   * Each line with single spaces and without what nobody can see, much as {@link TypedName#clean}
   * leaves a name, with one empty line at most between two of them, and none before or after. Empty
   * when nothing is left that anybody can see.
   *
   * <p>Unlike in a name, what only changes how the character before it looks stays there: emojis
   * are joined with it, and Persian and other languages write some words with it. An emoji that is
   * newer than this Java stays, too.
   *
   * @param typed or null
   */
  public static String clean(String typed) {
    if (typed == null) {
      return "";
    }
    var lines = new ArrayList<String>();
    for (var line : withUsualLineEnds(typed).lines().toList()) {
      var cleaned = cleanLine(line);
      if (!cleaned.isEmpty() || !lines.isEmpty() && !lines.getLast().isEmpty()) {
        lines.add(cleaned);
      }
    }
    return String.join("\n", lines).strip();
  }

  private static String cleanLine(String line) {
    var clean = new StringBuilder();
    var isApart = false;
    for (var place = 0; place < line.length(); ) {
      var one = line.codePointAt(place);
      place += Character.charCount(one);
      if (isJoiner(one) || isSelector(one)) {
        if (!isApart && canFollow(clean, one)) {
          clean.appendCodePoint(one);
        }
      } else if (isSpace(one)) {
        isApart = true;
      } else if (!TypedName.hasUnseen(Character.toString(one))) {
        if (isApart && !clean.isEmpty()) {
          clean.append(' ');
        }
        isApart = false;
        clean.appendCodePoint(one);
      }
    }
    return clean.toString();
  }

  /** Two of them at most after each character that is seen: a selector, and then a joiner. */
  private static boolean canFollow(StringBuilder clean, int one) {
    if (clean.isEmpty()) {
      return false;
    }
    var last = clean.codePointBefore(clean.length());
    return !isJoiner(last) && (!isSelector(last) || isJoiner(one));
  }

  private static boolean isJoiner(int one) {
    return one == NON_JOINER || one == JOINER;
  }

  /** Such as the one that makes a colourful heart of a black one. */
  private static boolean isSelector(int one) {
    return one >= 0xFE00 && one <= 0xFE0F;
  }

  /** Every kind of space, and what is no character. */
  private static boolean isSpace(int one) {
    return switch (Character.getType(one)) {
      case Character.SPACE_SEPARATOR,
          Character.LINE_SEPARATOR,
          Character.PARAGRAPH_SEPARATOR,
          Character.CONTROL,
          Character.SURROGATE,
          Character.PRIVATE_USE ->
          true;
      // Unicode never gives these to anything. All others can be newer than this Java.
      case Character.UNASSIGNED -> (one & 0xFFFE) == 0xFFFE || one >= 0xFDD0 && one <= 0xFDEF;
      default -> false;
    };
  }

  /** Those that Java doesn't take for one: of other programs, and of Unicode. */
  private static String withUsualLineEnds(String text) {
    return text.replace('\u000B', '\n')
        .replace('\f', '\n')
        .replace('\u0085', '\n')
        .replace('\u2028', '\n')
        .replace('\u2029', '\n');
  }
}
