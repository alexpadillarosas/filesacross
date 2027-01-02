package com.filesacross.transfers.pdf;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.text.Bidi;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Puts the letters of a text together as they are written: joined, in the right direction, with
 * their accents in the right place, and in lines that fit. Java itself knows how, and PDFBox
 * doesn't. Nothing is ever shortened.
 */
final class Letters {

  private static final FontRenderContext EXACT = new FontRenderContext(null, true, true);

  private Letters() {}

  /**
   * Letters of one font, from left to right.
   *
   * @param glyphs their numbers in the font
   * @param places x and y for each one, and at last the x where the next run begins
   */
  record Run(Alphabet alphabet, List<Integer> glyphs, List<Float> places) {

    float x(int glyph) {
      return places.get(2 * glyph);
    }

    float y(int glyph) {
      return places.get(2 * glyph + 1);
    }

    float width() {
      return places.getLast();
    }
  }

  /**
   * One line.
   *
   * @param text as somebody typed it, in the order in which it is read
   * @param isPlain whether each letter stands for itself, so that a program can read it from the
   *     letters alone
   */
  record Line(String text, List<Run> runs, boolean isPlain) {

    /** In thousandths of the size of the letters. */
    float width() {
      return (float) runs.stream().mapToDouble(Run::width).sum();
    }
  }

  /** Whether a font has every letter. In the place of any other one, a PDF has a box. */
  static boolean canPrint(String text) {
    return pieces(text, 0, text.length()).stream().allMatch(Piece::canPrint);
  }

  /**
   * @param decidesDirection whether the first letter decides in which direction it is read. Not for
   *     a sentence of ours, which can begin with a name in another alphabet
   * @param width of a line, in thousandths of the size of the letters
   */
  static List<Line> lines(String text, boolean decidesDirection, float width) {
    if (text.isBlank()) {
      return List.of();
    }
    var directions =
        new Bidi(
            text,
            decidesDirection ? Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT : Bidi.DIRECTION_LEFT_TO_RIGHT);
    var words = BreakIterator.getLineInstance(Locale.ENGLISH);
    words.setText(text);
    var signs = BreakIterator.getCharacterInstance(Locale.ENGLISH);
    signs.setText(text);
    var lines = new ArrayList<Line>();
    var start = 0;
    while (start < text.length()) {
      var end = longest(text, directions, start, words, width);
      if (end == start) {
        // One word is longer than a line. It is broken, but never between a letter and its accent.
        end = longest(text, directions, start, signs, width);
      }
      if (end == start) {
        end = signs.following(start);
      }
      lines.add(line(text, directions, start, end));
      start = end;
    }
    return lines;
  }

  /** The last place where the line can end, or its start when nothing fits. */
  private static int longest(
      String text, Bidi directions, int start, BreakIterator places, float width) {
    var end = start;
    for (var next = places.following(start); next != BreakIterator.DONE; next = places.next()) {
      if (line(text, directions, start, next).width() > width) {
        break;
      }
      end = next;
    }
    return end;
  }

  /** Without the space at its end, where it was broken. */
  private static Line line(String text, Bidi directions, int start, int end) {
    var last = end;
    while (last > start + 1 && Character.isWhitespace(text.charAt(last - 1))) {
      last--;
    }
    var line = directions.createLineBidi(start, last);
    var levels = new byte[line.getRunCount()];
    var parts = new Integer[levels.length];
    for (var part = 0; part < levels.length; part++) {
      levels[part] = (byte) line.getRunLevel(part);
      parts[part] = part;
    }
    Bidi.reorderVisually(levels, 0, parts, 0, parts.length);
    var runs = new ArrayList<Run>();
    var isPlain = true;
    for (var part : parts) {
      var from = start + line.getRunStart(part);
      var to = start + line.getRunLimit(part);
      var isToLeft = line.getRunLevel(part) % 2 == 1;
      var ofOneFont = new ArrayList<Run>();
      for (var piece : pieces(text, from, to)) {
        var run = together(text, piece, isToLeft);
        isPlain &= !isToLeft && standsForItself(text, piece, run);
        ofOneFont.add(isToLeft ? 0 : ofOneFont.size(), run);
      }
      runs.addAll(ofOneFont);
    }
    return new Line(text.substring(start, last), runs, isPlain);
  }

  private static boolean standsForItself(String text, Piece piece, Run run) {
    return piece.alphabet() == Alphabet.LATIN
        && piece.canPrint()
        && run.glyphs().size() == piece.end() - piece.start()
        && text.substring(piece.start(), piece.end())
            .codePoints()
            .allMatch(sign -> Character.getType(sign) != Character.NON_SPACING_MARK);
  }

  /** A part of a text that one font can print, or that none can. */
  private record Piece(int start, int end, Alphabet alphabet, boolean canPrint) {}

  /** A letter stays together with its accents. */
  private static List<Piece> pieces(String text, int start, int end) {
    var pieces = new ArrayList<Piece>();
    var signs = BreakIterator.getCharacterInstance(Locale.ENGLISH);
    signs.setText(text.substring(start, end));
    var from = signs.first();
    for (var to = signs.next(); to != BreakIterator.DONE; to = signs.next()) {
      var piece = piece(text, start + from, start + to, pieces.isEmpty() ? null : pieces.getLast());
      from = to;
      if (!pieces.isEmpty()
          && pieces.getLast().alphabet() == piece.alphabet()
          && pieces.getLast().canPrint() == piece.canPrint()) {
        piece =
            new Piece(pieces.removeLast().start(), piece.end(), piece.alphabet(), piece.canPrint());
      }
      pieces.add(piece);
    }
    return pieces;
  }

  /**
   * @param before a space goes with it, so that a name of two words stays in one piece. Null at the
   *     beginning
   */
  private static Piece piece(String text, int start, int end, Piece before) {
    var sign = text.substring(start, end);
    if (before != null && sign.isBlank() && has(before.alphabet(), sign) && before.canPrint()) {
      return new Piece(start, end, before.alphabet(), true);
    }
    for (var one : Alphabet.values()) {
      if (has(one, sign)) {
        return new Piece(start, end, one, true);
      }
    }
    return new Piece(start, end, Alphabet.LATIN, false);
  }

  private static boolean has(Alphabet alphabet, String sign) {
    return alphabet.font().canDisplayUpTo(sign) < 0;
  }

  private static Run together(String text, Piece piece, boolean isToLeft) {
    var letters =
        piece.canPrint() ? text.substring(piece.start(), piece.end()).toCharArray() : null;
    var glyphs = new ArrayList<Integer>();
    var places = new ArrayList<Float>();
    var font = piece.alphabet().font();
    if (letters == null) {
      // The box, once for each sign, and the same in every direction.
      var count = text.codePointCount(piece.start(), piece.end());
      var width = font.createGlyphVector(EXACT, new int[] {0}).getGlyphMetrics(0).getAdvance();
      for (var box = 0; box < count; box++) {
        glyphs.add(0);
        places.add(box * width);
        places.add(0f);
      }
      places.add(count * width);
      return new Run(piece.alphabet(), glyphs, places);
    }
    var drawn =
        font.layoutGlyphVector(
            EXACT,
            letters,
            0,
            letters.length,
            isToLeft ? Font.LAYOUT_RIGHT_TO_LEFT : Font.LAYOUT_LEFT_TO_RIGHT);
    for (var glyph = 0; glyph < drawn.getNumGlyphs(); glyph++) {
      // Java has such numbers for what became a part of another letter.
      if (drawn.getGlyphCode(glyph) < font.getNumGlyphs()) {
        var place = drawn.getGlyphPosition(glyph);
        glyphs.add(drawn.getGlyphCode(glyph));
        places.add((float) place.getX());
        places.add((float) -place.getY());
      }
    }
    places.add((float) drawn.getGlyphPosition(drawn.getNumGlyphs()).getX());
    return new Run(piece.alphabet(), glyphs, places);
  }
}
