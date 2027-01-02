package com.filesacross.transfers.pdf;

import java.awt.Font;
import java.awt.FontFormatException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.EnumMap;
import java.util.Map;

/**
 * The letters that a PDF can print, each with its font. They come with the program, because the
 * server has other fonts than this computer, and a PDF must look the same everywhere.
 *
 * <p>They are the unchanged regular, hinted fonts of
 * https://github.com/notofonts/notofonts.github.io at the commit
 * 08a5a5754f1c3f50860e46818dcc46c8f0878099, under the licence in the OFL.txt beside them.
 */
enum Alphabet {
  /** Also Greek and Cyrillic, all signs, and the box for whatever no font has. It comes first. */
  LATIN("NotoSans"),
  ARABIC("NotoSansArabic"),
  HEBREW("NotoSansHebrew"),
  DEVANAGARI("NotoSansDevanagari"),
  THAI("NotoSansThai");

  /**
   * How big the fonts are when letters are put together, so that every place is in the unit of a
   * PDF: a thousandth of the size.
   */
  static final int UNIT = 1000;

  private final String file;

  Alphabet(String name) {
    file = name + "-Regular.ttf";
  }

  byte[] content() {
    try (var font = Alphabet.class.getResourceAsStream(file)) {
      return font.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  Font font() {
    return Loaded.FONTS.get(this);
  }

  /**
   * Once for the whole program: Java keeps a file for each one until the program ends. When this
   * fails, it fails for as long as the program runs.
   */
  private static final class Loaded {

    private static final Map<Alphabet, Font> FONTS = new EnumMap<>(Alphabet.class);

    static {
      for (var one : values()) {
        try {
          FONTS.put(
              one,
              Font.createFont(Font.TRUETYPE_FONT, new ByteArrayInputStream(one.content()))
                  .deriveFont((float) UNIT));
        } catch (IOException | FontFormatException e) {
          throw new IllegalStateException("A font of the program can't be used", e);
        }
      }
    }
  }
}
