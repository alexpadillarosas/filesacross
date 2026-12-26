package com.filesacross.core.names;

import java.lang.Character.UnicodeScript;
import java.util.EnumSet;
import java.util.stream.Collectors;

/** Which alphabets the letters of a name are from. */
public final class Alphabets {

  /** Digits, signs, and marks that belong to the letter before them. */
  private static final EnumSet<UnicodeScript> OF_NONE =
      EnumSet.of(UnicodeScript.COMMON, UnicodeScript.INHERITED, UnicodeScript.UNKNOWN);

  /** Japanese, Korean and Chinese names use several of these together. */
  private static final EnumSet<UnicodeScript> WRITTEN_TOGETHER =
      EnumSet.of(
          UnicodeScript.HAN,
          UnicodeScript.HIRAGANA,
          UnicodeScript.KATAKANA,
          UnicodeScript.BOPOMOFO,
          UnicodeScript.HANGUL);

  private Alphabets() {}

  /** Whether a name has letters of more than one, such as a Cyrillic "а" in a Latin word. */
  public static boolean areMixedIn(String name) {
    return name.codePoints()
            .mapToObj(UnicodeScript::of)
            .filter(script -> !OF_NONE.contains(script))
            .map(script -> WRITTEN_TOGETHER.contains(script) ? UnicodeScript.HAN : script)
            .collect(Collectors.toSet())
            .size()
        > 1;
  }
}
