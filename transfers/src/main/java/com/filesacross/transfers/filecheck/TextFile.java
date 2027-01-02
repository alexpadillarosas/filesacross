package com.filesacross.transfers.filecheck;

import com.filesacross.transfers.filecheck.Examination.Depth;
import java.util.Arrays;
import java.util.Locale;

/**
 * A file that stands as text in an XML, in Base64. Some say that they are one, and one that has the
 * name of a file is one, too. Of all other text it is a file when it begins like one: a sum or a
 * signature in Base64 isn't.
 */
final class TextFile implements AutoCloseable {

  private static final String LINK = "data:";
  private static final String LINK_END = ";base64,";

  /** The longest beginning of such a link that is waited for. */
  private static final int LONGEST_LINK = 200;

  /** Fewer say nothing. */
  private static final int SMALLEST = 8;

  private final Examination examination;
  private final Unpacking unpacking;
  private final Depth depth;

  private boolean isSaid;
  private String name;

  /** Whether there is anything but space. */
  private boolean hasText;

  /** The first characters, as long as they can be the beginning of a link. */
  private final StringBuilder link = new StringBuilder();

  private boolean isLinkOver;

  /** Whether it can't be Base64 any more. */
  private boolean isOther;

  private final byte[] kept = new byte[1 << 13];
  private int count;
  private int bits;
  private int letters;
  private int fillers;
  private boolean isFile;
  private Unpacking.Piece piece;

  TextFile(Examination examination, Unpacking unpacking, Depth depth) {
    this.examination = examination;
    this.unpacking = unpacking;
    this.depth = depth;
  }

  /**
   * A new text.
   *
   * @param isSaid whether the XML says that this is in Base64
   * @param name that it says, or null
   */
  void begin(boolean isSaid, String name) {
    close();
    this.isSaid = isSaid || name != null;
    this.name = name;
    hasText = false;
    link.setLength(0);
    isLinkOver = false;
    isOther = false;
    count = 0;
    bits = 0;
    letters = 0;
    fillers = 0;
    isFile = false;
  }

  void add(char[] from, int start, int length) {
    for (var at = start; at < start + length && !isOther; at++) {
      if (!Character.isWhitespace(from[at])) {
        add(from[at]);
      }
    }
  }

  private void add(char one) {
    if (!hasText) {
      hasText = true;
      if (name != null) {
        // By its name already, whatever is in it.
        examination.kindOf(name);
      }
    }
    if (isLinkOver) {
      decode(one);
      return;
    }
    link.append(one);
    var isLink = LINK.regionMatches(true, 0, link.toString(), 0, Math.min(5, link.length()));
    if (isLink && link.length() < LONGEST_LINK) {
      if (link.length() > LINK.length()
          && link.toString().toLowerCase(Locale.ROOT).endsWith(LINK_END)) {
        isLinkOver = true;
        isSaid = true;
      }
      return;
    }
    // It is none, so these characters count as all others.
    isLinkOver = true;
    var waiting = link.toString();
    for (var at = 0; at < waiting.length() && !isOther; at++) {
      decode(waiting.charAt(at));
    }
  }

  private void decode(char one) {
    if (one == '=') {
      fillers++;
      return;
    }
    var value = valueOf(one);
    if (value < 0 || fillers > 0) {
      if (isSaid || isFile || startsAsFile()) {
        // Another program may read on where this one stops.
        throw new RefusedException(Why.DAMAGED, name);
      }
      isOther = true;
      return;
    }
    bits = bits << 6 | value;
    letters++;
    switch (letters & 3) {
      case 2 -> keep(bits >>> 4);
      case 3 -> keep(bits >>> 2);
      case 0 -> keep(bits);
      default -> {
        // Six bits are no byte yet.
      }
    }
  }

  private static int valueOf(char one) {
    if (one >= 'A' && one <= 'Z') {
      return one - 'A';
    }
    if (one >= 'a' && one <= 'z') {
      return one - 'a' + 26;
    }
    if (one >= '0' && one <= '9') {
      return one - '0' + 52;
    }
    return switch (one) {
      case '+', '-' -> 62;
      case '/', '_' -> 63;
      default -> -1;
    };
  }

  private void keep(int one) {
    kept[count++] = (byte) one;
    if (count == kept.length) {
      if (!isFile && !isSaid && !startsAsFile()) {
        // However long it is, its beginning said that it is something else.
        isOther = true;
        return;
      }
      write();
    }
  }

  private boolean startsAsFile() {
    if (count < SMALLEST || piece != null) {
      return false;
    }
    var beginning = Arrays.copyOf(kept, Math.min(count, Kind.BEGINNING));
    // A single tag would be found in text by chance, so an XML must say what it is.
    var isXml =
        beginning[0] == '<' && beginning[1] == '?' && beginning[2] == 'x' && beginning[3] == 'm';
    return Kind.isOtherFile(beginning)
        || Kind.ofContent(beginning).filter(kind -> kind != Kind.XML || isXml).isPresent();
  }

  private void write() {
    if (piece == null) {
      isFile = true;
      examination.countAttached(depth);
      piece = unpacking.begin();
    }
    piece.write(kept, count);
    count = 0;
  }

  /** All of the text was there. */
  void end() {
    if (!isLinkOver && !link.isEmpty()) {
      isLinkOver = true;
      var waiting = link.toString();
      for (var at = 0; at < waiting.length() && !isOther; at++) {
        decode(waiting.charAt(at));
      }
    }
    if (hasText && isSaid && letters == 0) {
      throw new RefusedException(Why.DAMAGED, name);
    }
    if (!isOther && letters > 0 && (isSaid || isFile || startsAsFile())) {
      if ((letters & 3) == 1 || fillers > 2) {
        throw new RefusedException(Why.DAMAGED, name);
      }
      write();
      var path = piece.finish();
      if (name == null) {
        examination.lookInsideUnnamed(path, depth);
      } else {
        examination.lookInside(path, name, depth);
      }
    }
    begin(false, null);
  }

  @Override
  public void close() {
    if (piece != null) {
      piece.close();
      piece = null;
    }
  }
}
