package com.filesacross.transfers.filecheck;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

/** The kinds of files that this program knows, by their name and by how they begin. */
enum Kind {
  PDF("pdf"),
  PNG("png"),
  JPG("jpg", "jpeg"),
  TIFF("tif", "tiff"),
  XML("xml"),
  ZIP("zip");

  /** So much of the beginning is enough for each question here. */
  static final int BEGINNING = 1024;

  private static final byte[] PNG_START = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
  private static final byte[] JPG_START = {(byte) 0xff, (byte) 0xd8, (byte) 0xff};
  private static final byte[] TIFF_LITTLE = {'I', 'I', 42, 0};
  private static final byte[] TIFF_BIG = {'M', 'M', 0, 42};
  private static final byte[] ZIP_START = {'P', 'K', 3, 4};
  private static final byte[] ZIP_EMPTY = {'P', 'K', 5, 6};

  /**
   * How programs, scripts and other containers begin, as far as one look tells it for certain. Only
   * for data inside an XML that doesn't say what it is: everywhere else, whatever isn't accepted is
   * refused anyway.
   */
  private static final List<byte[]> OTHERS =
      List.of(
          new byte[] {0x7f, 'E', 'L', 'F'},
          new byte[] {(byte) 0xcf, (byte) 0xfa, (byte) 0xed, (byte) 0xfe},
          new byte[] {(byte) 0xce, (byte) 0xfa, (byte) 0xed, (byte) 0xfe},
          new byte[] {(byte) 0xca, (byte) 0xfe, (byte) 0xba, (byte) 0xbe},
          new byte[] {(byte) 0xd0, (byte) 0xcf, 0x11, (byte) 0xe0, (byte) 0xa1, (byte) 0xb1},
          new byte[] {'R', 'a', 'r', '!', 0x1a, 7},
          new byte[] {'7', 'z', (byte) 0xbc, (byte) 0xaf, 0x27, 0x1c},
          new byte[] {(byte) 0x1f, (byte) 0x8b, 8, 0},
          new byte[] {(byte) 0x1f, (byte) 0x8b, 8, 8},
          "{\\rtf".getBytes(StandardCharsets.US_ASCII),
          "#!/".getBytes(StandardCharsets.US_ASCII),
          "MSCF\0\0\0\0".getBytes(StandardCharsets.US_ASCII));

  private final List<String> endings;

  Kind(String... endings) {
    this.endings = List.of(endings);
  }

  /** What the last end of a name says, whatever stands before it. */
  static Optional<Kind> ofName(String name) {
    var last = name.substring(name.lastIndexOf('/') + 1);
    var dot = last.lastIndexOf('.');
    if (dot < 1) {
      return Optional.empty();
    }
    var ending = last.substring(dot + 1).toLowerCase(Locale.ROOT);
    return Stream.of(values()).filter(kind -> kind.endings.contains(ending)).findFirst();
  }

  /**
   * What the content says. Nothing for everything else.
   *
   * @param beginning the first {@link #BEGINNING} bytes, or all when there are fewer
   */
  static Optional<Kind> ofContent(byte[] beginning) {
    if (startsWith(beginning, PNG_START)) {
      return Optional.of(PNG);
    }
    if (startsWith(beginning, JPG_START)) {
      return Optional.of(JPG);
    }
    if (startsWith(beginning, TIFF_LITTLE) || startsWith(beginning, TIFF_BIG)) {
      return Optional.of(TIFF);
    }
    if (startsWith(beginning, ZIP_START) || startsWith(beginning, ZIP_EMPTY)) {
      return Optional.of(ZIP);
    }
    if (looksLikeXml(beginning)) {
      return Optional.of(XML);
    }
    return isPdf(beginning) ? Optional.of(PDF) : Optional.empty();
  }

  /**
   * Some programs write a line or a mark before a PDF, and common readers open those. What stands
   * there can't be the beginning of anything else that is known here, or it would be both.
   */
  private static boolean isPdf(byte[] beginning) {
    var at = new String(beginning, StandardCharsets.ISO_8859_1).indexOf("%PDF-");
    if (at <= 0) {
      return at == 0;
    }
    var before = Arrays.copyOf(beginning, at);
    // A ZIP can have something before it, too.
    return !new String(before, StandardCharsets.ISO_8859_1).contains("PK")
        && !startsWith(before, "MZ")
        && !isOtherFile(beginning);
  }

  /** Text that begins with a tag. A web page does too, so {@link #isWebPage} is asked first. */
  private static boolean looksLikeXml(byte[] beginning) {
    return textOf(beginning).stripLeading().startsWith("<") && !isWebPage(beginning);
  }

  private static boolean isWebPage(byte[] beginning) {
    var text = textOf(beginning).stripLeading().toLowerCase(Locale.ROOT);
    return text.contains("<!doctype html") || text.contains("<html");
  }

  /** Every second byte of UTF-16 is empty for the letters that matter here. */
  private static String textOf(byte[] beginning) {
    var isWide =
        startsWith(beginning, new byte[] {(byte) 0xff, (byte) 0xfe})
            || startsWith(beginning, new byte[] {(byte) 0xfe, (byte) 0xff})
            || startsWith(beginning, new byte[] {'<', 0})
            || startsWith(beginning, new byte[] {0, '<'});
    var text = new String(beginning, StandardCharsets.ISO_8859_1);
    return isWide
        ? text.replace("\0", "").replace("\u00ff\u00fe", "").replace("\u00fe\u00ff", "")
        : text.startsWith("\u00ef\u00bb\u00bf") ? text.substring(3) : text;
  }

  /** Whether data that doesn't say what it is begins like a file that nobody may send here. */
  static boolean isOtherFile(byte[] beginning) {
    return OTHERS.stream().anyMatch(other -> startsWith(beginning, other))
        || isWindowsProgram(beginning)
        || isWebPage(beginning);
  }

  /** Two letters alone would also be found by chance. */
  private static boolean isWindowsProgram(byte[] beginning) {
    if (!startsWith(beginning, "MZ") || beginning.length < 64) {
      return false;
    }
    var at = (beginning[60] & 0xff) | (beginning[61] & 0xff) << 8 | (beginning[62] & 0xff) << 16;
    return at < beginning.length - 1 && beginning[at] == 'P' && beginning[at + 1] == 'E';
  }

  private static boolean startsWith(byte[] beginning, String wanted) {
    return startsWith(beginning, wanted.getBytes(StandardCharsets.US_ASCII));
  }

  private static boolean startsWith(byte[] beginning, byte[] wanted) {
    return beginning.length >= wanted.length
        && Arrays.equals(beginning, 0, wanted.length, wanted, 0, wanted.length);
  }
}
