package com.filesacross.transfers.filecheck;

import com.filesacross.transfers.filecheck.Examination.Depth;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipException;

/**
 * Looks into a ZIP. Programs read one in two ways: by the index at its end, or from the beginning.
 * A file that looks different in the two shows a harmless content to one program and another
 * content to the next one. So both are read here, and must say the same: every byte belongs to
 * exactly one file or to the index.
 */
final class ZipLook {

  private static final long FILE = 0x04034b50L;
  private static final long INDEXED = 0x02014b50L;
  private static final long END = 0x06054b50L;
  private static final long LONG_END = 0x06064b50L;
  private static final long LONG_PLACE = 0x07064b50L;
  private static final long AFTERWARDS = 0x08074b50L;

  private static final int END_LENGTH = 22;
  private static final int LONG_PLACE_LENGTH = 20;
  private static final int FILE_LENGTH = 30;

  /** The true number doesn't fit, and stands in another place. */
  private static final long ELSEWHERE = 0xffffffffL;

  private static final int LONGEST_NAME = 1024;

  /** Signs of a password: the file itself, a stronger way, and hidden names. */
  private static final int PROTECTED = 1 | 1 << 6 | 1 << 13;

  /** The sizes follow after the content. */
  private static final int SIZES_AFTER = 1 << 3;

  private static final int NAME_IS_UTF_8 = 1 << 11;

  private static final int STORED = 0;
  private static final int DEFLATED = 8;

  /** The way of AES. The true one stands elsewhere. */
  private static final int PROTECTED_WAY = 99;

  private static final int LONG_NUMBERS = 1;
  private static final int NAME_AGAIN = 0x7075;

  private static final Pattern DRIVE = Pattern.compile("[A-Za-z]:.*", Pattern.DOTALL);
  private static final Pattern CONTROL = Pattern.compile("\\p{Cc}");

  private final Examination examination;
  private final Unpacking unpacking;

  ZipLook(Examination examination, Unpacking unpacking) {
    this.examination = examination;
    this.unpacking = unpacking;
  }

  /**
   * A file as the index names it.
   *
   * @param raw the bytes of its name
   * @param packed its size in the ZIP
   * @param place where it begins
   */
  private record Entry(
      byte[] raw,
      String name,
      boolean isFolder,
      int flags,
      int way,
      long sum,
      long packed,
      long size,
      long place) {}

  /** Where the index is, and how many files it names. */
  private record Index(long place, long length, long count) {}

  void look(Path file, Depth depth) {
    try (var reading = Reading.of(file)) {
      reading.order(ByteOrder.LITTLE_ENDIAN);
      var index = findIndex(reading);
      var entries = readIndex(reading, index);
      refuseOtherContainers(entries);
      checkNames(entries);
      for (var entry : entries) {
        if (!entry.isFolder()) {
          examination.kindOf(entry.name());
        }
      }
      if (entries.stream().allMatch(Entry::isFolder)) {
        throw new RefusedException(Why.DAMAGED);
      }
      entries.sort(Comparator.comparingLong(Entry::place));
      for (var at = 0; at < entries.size(); at++) {
        var end = at + 1 < entries.size() ? entries.get(at + 1).place() : index.place();
        lookAt(reading, entries.get(at), end, at == 0, depth);
      }
    }
  }

  private static RefusedException damaged() {
    return new RefusedException(Why.DAMAGED);
  }

  /** It ends exactly where the file ends, with its comment. */
  private static Index findIndex(Reading reading) {
    var length = (int) Math.min(reading.size(), END_LENGTH + 0xffff);
    var from = reading.size() - length;
    var end = reading.goTo(from).bytes(length);
    for (var at = length - END_LENGTH; at >= 0; at--) {
      if (end[at] == 'P' && end[at + 1] == 'K' && end[at + 2] == 5 && end[at + 3] == 6) {
        reading.goTo(from + at + END_LENGTH - 2);
        if (reading.two() == reading.left()) {
          refuseSecondIndex(end, at);
          return readEnd(reading, from + at);
        }
      }
    }
    throw damaged();
  }

  /**
   * Many programs take the last mark for an end that they find, however long its comment says that
   * it is. So nothing in the comment, or across its beginning, may look like a part of a ZIP.
   */
  private static void refuseSecondIndex(byte[] end, int before) {
    for (var at = before + 1; at + 4 <= end.length; at++) {
      if (end[at] == 'P' && end[at + 1] == 'K') {
        var mark = end[at + 2] << 8 | end[at + 3];
        if (mark == 0x0102
            || mark == 0x0304
            || mark == 0x0506
            || mark == 0x0606
            || mark == 0x0607) {
          throw damaged();
        }
      }
    }
  }

  private static Index readEnd(Reading reading, long place) {
    reading.goTo(place);
    if (reading.four() != END) {
      throw damaged();
    }
    var disk = reading.two();
    var diskOfIndex = reading.two();
    long here = reading.two();
    long count = reading.two();
    var length = reading.four();
    var start = reading.four();
    var end = place;
    var isLong =
        place >= LONG_PLACE_LENGTH && reading.goTo(place - LONG_PLACE_LENGTH).four() == LONG_PLACE;
    if (isLong) {
      reading.four();
      var longEnd = reading.eight();
      if (reading.four() != 1 || reading.goTo(longEnd).four() != LONG_END) {
        throw damaged();
      }
      var rest = reading.eight();
      if (rest < 44 || rest != place - LONG_PLACE_LENGTH - reading.at()) {
        throw damaged();
      }
      reading.skip(4);
      if (reading.four() != 0 || reading.four() != 0) {
        throw damaged();
      }
      var longHere = reading.eight();
      var longCount = reading.eight();
      var longLength = reading.eight();
      var longStart = reading.eight();
      // Whoever doesn't know the long numbers reads the short ones, so those can't say something
      // else.
      if (here != longHere && here != 0xffff
          || count != longCount && count != 0xffff
          || length != longLength && length != ELSEWHERE
          || start != longStart && start != ELSEWHERE) {
        throw damaged();
      }
      here = longHere;
      count = longCount;
      length = longLength;
      start = longStart;
      end = longEnd;
    }
    if (disk != 0 && disk != 0xffff
        || diskOfIndex != 0 && diskOfIndex != 0xffff
        || here != count
        || start > end
        || length != end - start) {
      throw damaged();
    }
    return new Index(start, length, count);
  }

  private List<Entry> readIndex(Reading reading, Index index) {
    var entries = new ArrayList<Entry>();
    var end = index.place() + index.length();
    reading.goTo(index.place());
    while (reading.at() < end) {
      // Before its name is kept, so that very many of them never fill the memory.
      unpacking.countFile();
      entries.add(readIndexed(reading));
    }
    if (reading.at() != end || entries.size() != index.count()) {
      throw damaged();
    }
    return entries;
  }

  private static Entry readIndexed(Reading reading) {
    if (reading.four() != INDEXED) {
      throw damaged();
    }
    reading.one();
    var system = reading.one();
    reading.two();
    var flags = reading.two();
    var way = reading.two();
    reading.four();
    var sum = reading.four();
    var packed = reading.four();
    var size = reading.four();
    var nameLength = reading.two();
    var moreLength = reading.two();
    var commentLength = reading.two();
    var disk = reading.two();
    reading.two();
    var rights = reading.four();
    var place = reading.four();
    if (nameLength == 0 || nameLength > LONGEST_NAME) {
      throw damaged();
    }
    var raw = reading.bytes(nameLength);
    var name = nameOf(raw, flags);
    var numbers = readMore(reading, moreLength, name, new Numbers(size, packed, place));
    size = numbers.size();
    packed = numbers.packed();
    place = numbers.place();
    reading.skip(commentLength);
    if (disk != 0 && disk != 0xffff || size == ELSEWHERE || packed == ELSEWHERE) {
      throw damaged();
    }
    if ((flags & PROTECTED) != 0 || way == PROTECTED_WAY) {
      // The whole ZIP is what needs the password, so no file in it is named.
      throw new RefusedException(Why.PASSWORD);
    }
    // Unix and macOS write what kind of thing it is: a file, a folder, or for example a link.
    var type = system == 3 || system == 19 ? (int) (rights >>> 28) : 0;
    var isFolder = name.endsWith("/");
    if (type != 0 && type != (isFolder ? 4 : 8)) {
      throw new RefusedException(Why.NOT_ACCEPTED, name);
    }
    if (isFolder && size != 0) {
      throw new RefusedException(Why.DAMAGED, name);
    }
    return new Entry(raw, name, isFolder, flags, way, sum, packed, size, place);
  }

  private record Numbers(long size, long packed, long place) {}

  /** What stands behind a name. It is read to its end. */
  private static Numbers readMore(Reading reading, int length, String name, Numbers found) {
    var end = reading.at() + length;
    var numbers = found;
    while (reading.at() + 4 <= end) {
      var kind = reading.two();
      var fieldLength = reading.two();
      var fieldEnd = reading.at() + fieldLength;
      if (fieldEnd > end) {
        throw damaged();
      }
      if (kind == LONG_NUMBERS) {
        // In this order, and only those that don't fit in their own place.
        var size = numbers.size();
        size = size == ELSEWHERE ? longNumber(reading, fieldEnd) : size;
        var packed = numbers.packed();
        packed = packed == ELSEWHERE ? longNumber(reading, fieldEnd) : packed;
        var place = numbers.place();
        place = place == ELSEWHERE ? longNumber(reading, fieldEnd) : place;
        numbers = new Numbers(size, packed, place);
      } else if (kind == NAME_AGAIN && fieldLength > 5) {
        reading.skip(5);
        if (!isSameKindOfName(name, nameOf(reading.bytes(fieldLength - 5), NAME_IS_UTF_8))) {
          throw new RefusedException(Why.DAMAGED, name);
        }
      }
      reading.goTo(fieldEnd);
    }
    reading.goTo(end);
    return numbers;
  }

  private static long longNumber(Reading reading, long end) {
    if (reading.at() + 8 > end) {
      throw damaged();
    }
    return reading.eight();
  }

  /** Many programs write UTF-8 without saying so. What isn't any is in the way of the first PCs. */
  private static String nameOf(byte[] raw, int flags) {
    String name;
    try {
      name = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
    } catch (CharacterCodingException _) {
      if ((flags & NAME_IS_UTF_8) != 0) {
        throw damaged();
      }
      name = new String(raw, Charset.forName("IBM437"));
    }
    return name.replace('\\', '/');
  }

  /** A second name for programs that know more letters. It can't lead anywhere else. */
  private static boolean isSameKindOfName(String name, String again) {
    return isSafe(again)
        && name.endsWith("/") == again.endsWith("/")
        && Kind.ofName(name).equals(Kind.ofName(again));
  }

  /** Word files, electronic books, and programs for Java are ZIPs too. */
  private static void refuseOtherContainers(List<Entry> entries) {
    for (var entry : entries) {
      if (entry.name().equals("[Content_Types].xml")
          || entry.name().equals("mimetype")
          || entry.name().equalsIgnoreCase("META-INF/MANIFEST.MF")) {
        throw new RefusedException(Why.WRONG_KIND);
      }
    }
  }

  private static void checkNames(List<Entry> entries) {
    var seen = new HashSet<String>();
    for (var entry : entries) {
      if (!isSafe(entry.name()) || !seen.add(comparable(entry.name()))) {
        throw new RefusedException(Why.DAMAGED, entry.name());
      }
    }
  }

  private static boolean isSafe(String name) {
    return !name.startsWith("/")
        && !DRIVE.matcher(name).matches()
        && !CONTROL.matcher(name).find()
        && Arrays.stream(name.split("/", -1)).noneMatch(".."::equals);
  }

  /** The same for two names that are one file on some computer. */
  private static String comparable(String name) {
    var parts =
        Arrays.stream(name.split("/", -1))
            .filter(part -> !part.isEmpty() && !part.equals("."))
            .toList();
    return Normalizer.normalize(String.join("/", parts), Normalizer.Form.NFKC)
        .toLowerCase(Locale.ROOT);
  }

  /** From its own beginning to that of the next one there is nothing else. */
  private void lookAt(Reading reading, Entry entry, long end, boolean isFirst, Depth depth) {
    if (isFirst && entry.place() != 0) {
      throw damaged();
    }
    if (reading.goTo(entry.place()).four() != FILE) {
      throw damaged();
    }
    reading.two();
    var flags = reading.two();
    var way = reading.two();
    reading.four();
    var sum = reading.four();
    var packed = reading.four();
    var size = reading.four();
    var nameLength = reading.two();
    var moreLength = reading.two();
    if (nameLength != entry.raw().length
        || !Arrays.equals(reading.bytes(nameLength), entry.raw())
        || way != entry.way()
        || (flags & PROTECTED) != 0
        || (flags & SIZES_AFTER) != (entry.flags() & SIZES_AFTER)) {
      throw new RefusedException(Why.DAMAGED, entry.name());
    }
    var isAfter = (flags & SIZES_AFTER) != 0;
    if (isAfter && way == STORED && entry.packed() > 0) {
      // Whoever reads from the beginning can only guess where such a file ends.
      throw damaged();
    }
    var here = readMore(reading, moreLength, entry.name(), new Numbers(size, packed, 0));
    if (!isSame(sum, entry.sum(), isAfter)
        || !isSame(here.packed(), entry.packed(), isAfter)
        || !isSame(here.size(), entry.size(), isAfter)) {
      throw new RefusedException(Why.DAMAGED, entry.name());
    }
    var content = reading.at();
    if (content + entry.packed() > end) {
      throw new RefusedException(Why.DAMAGED, entry.name());
    }
    checkAfter(reading.goTo(content + entry.packed()), entry, end, isAfter);
    reading.goTo(content);
    if (entry.isFolder()) {
      if (entry.packed() > 2) {
        throw new RefusedException(Why.DAMAGED, entry.name());
      }
      return;
    }
    try (var piece = unpacking.begin()) {
      unpack(reading, entry, piece);
      examination.lookInside(piece.finish(), entry.name(), depth);
    }
  }

  private static boolean isSame(long here, long inIndex, boolean isAfter) {
    return here == inIndex || isAfter && here == 0;
  }

  /** What may follow the content: its sum and sizes, with or without a mark, in short or long. */
  private static void checkAfter(Reading reading, Entry entry, long end, boolean isAfter) {
    var left = end - reading.at();
    if (left == 0) {
      return;
    }
    if (isAfter && (left == 12 || left == 16 || left == 20 || left == 24)) {
      var isMarked = left == 16 || left == 24;
      var isLong = left >= 20;
      if ((!isMarked || reading.four() == AFTERWARDS)
          && reading.four() == entry.sum()
          && (isLong ? reading.eight() : reading.four()) == entry.packed()
          && (isLong ? reading.eight() : reading.four()) == entry.size()) {
        return;
      }
    }
    throw new RefusedException(Why.DAMAGED, entry.name());
  }

  private static void unpack(Reading reading, Entry entry, Unpacking.Piece piece) {
    if (entry.way() != STORED && entry.way() != DEFLATED) {
      throw new RefusedException(Why.NOT_SCANNABLE, entry.name());
    }
    var sum = new CRC32();
    var size = 0L;
    var inflater = new Inflater(true);
    try {
      var packed = reading.part(entry.packed());
      InputStream content =
          entry.way() == STORED ? packed : new InflaterInputStream(packed, inflater, 1 << 13);
      var buffer = new byte[1 << 16];
      for (var count = content.read(buffer); count >= 0; count = content.read(buffer)) {
        piece.write(buffer, count);
        sum.update(buffer, 0, count);
        size += count;
      }
      if (entry.way() == DEFLATED && inflater.getBytesRead() != entry.packed()) {
        throw damaged();
      }
    } catch (ZipException | EOFException | RefusedException e) {
      throw new RefusedException(
          e instanceof RefusedException refused ? refused.why() : Why.DAMAGED, entry.name());
    } catch (IOException _) {
      throw new DiskException();
    } finally {
      inflater.end();
    }
    if (size != entry.size() || sum.getValue() != entry.sum()) {
      throw new RefusedException(Why.DAMAGED, entry.name());
    }
  }
}
