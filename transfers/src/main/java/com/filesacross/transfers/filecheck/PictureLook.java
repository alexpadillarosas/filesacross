package com.filesacross.transfers.filecheck;

import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

/**
 * Whether a picture is one, and how many dots it has. Nothing is drawn: what draws a picture can be
 * attacked by it.
 */
final class PictureLook {

  /** More than an A0 poster at 600 dots an inch. Drawing it later would need all the memory. */
  private static final long MOST_DOTS = 1_000_000_000L;

  private static final int MOST_PAGES = 10_000;

  // Of a TIFF: where the content of a page lies and how long each piece is, in strips or in tiles.
  private static final int STRIPS = 273;
  private static final int STRIP_LENGTHS = 279;
  private static final int TILES = 324;
  private static final int TILE_LENGTHS = 325;

  /** Over all pages. One line of a poster can be a piece of its own. */
  private static final int MOST_PIECES = 10_000_000;

  /** So many are read at once, because the places and the lengths lie apart. */
  private static final int PIECES_AT_ONCE = 1024;

  private PictureLook() {}

  static void look(Path file, Kind kind) {
    try (var reading = Reading.of(file)) {
      switch (kind) {
        case PNG -> png(reading);
        case JPG -> jpg(reading);
        case TIFF -> tiff(reading);
        default -> throw new IllegalArgumentException(kind + " is no picture");
      }
    }
  }

  private static void checkDots(long width, long height) {
    if (width <= 0 || height <= 0) {
      throw new RefusedException(Why.DAMAGED);
    }
    if (width > MOST_DOTS / height) {
      throw new RefusedException(Why.TOO_MUCH);
    }
  }

  /** Chunk after chunk, up to one that says that it is the last, and nothing behind it. */
  private static void png(Reading reading) {
    reading.goTo(8);
    var isFirst = true;
    var hasContent = false;
    while (true) {
      var length = reading.four();
      var type = new String(reading.bytes(4), StandardCharsets.ISO_8859_1);
      if (isFirst != type.equals("IHDR") || isFirst && length != 13) {
        throw new RefusedException(Why.DAMAGED);
      }
      if (isFirst) {
        checkDots(reading.four(), reading.four());
        length -= 8;
        isFirst = false;
      }
      reading.skip(length + 4);
      hasContent |= type.equals("IDAT");
      if (type.equals("IEND")) {
        if (reading.left() != 0 || !hasContent) {
          throw new RefusedException(Why.DAMAGED);
        }
        return;
      }
    }
  }

  /** Up to the end of the first picture. Phones write more behind it, which programs ignore. */
  private static void jpg(Reading reading) {
    reading.goTo(2);
    var hasSize = false;
    while (true) {
      if (reading.one() != 0xff) {
        throw new RefusedException(Why.DAMAGED);
      }
      var marker = nextMarker(reading);
      if (marker == 0xd9) {
        // The end, before any content.
        throw new RefusedException(Why.DAMAGED);
      }
      var length = reading.two();
      if (length < 2) {
        throw new RefusedException(Why.DAMAGED);
      }
      var end = reading.at() + length - 2;
      if (isSize(marker)) {
        reading.one();
        var height = reading.two();
        checkDots(reading.two(), height);
        hasSize = true;
      }
      reading.goTo(end);
      if (marker == 0xda) {
        if (!hasSize) {
          throw new RefusedException(Why.DAMAGED);
        }
        if (skipContent(reading)) {
          return;
        }
      }
    }
  }

  private static boolean isSize(int marker) {
    return marker >= 0xc0 && marker <= 0xcf && marker != 0xc4 && marker != 0xc8 && marker != 0xcc;
  }

  private static int nextMarker(Reading reading) {
    var marker = reading.one();
    while (marker == 0xff) {
      marker = reading.one();
    }
    return marker;
  }

  /** True at the end of the picture. False before another part of it, whose marker is next. */
  private static boolean skipContent(Reading reading) {
    while (true) {
      if (reading.one() == 0xff) {
        var marker = nextMarker(reading);
        if (marker == 0xd9) {
          return true;
        }
        // An escaped byte, or a mark within the content.
        if (marker != 0 && (marker < 0xd0 || marker > 0xd7)) {
          reading.goTo(reading.at() - 2);
          return false;
        }
      }
    }
  }

  /** Every page names the next one, which can lie anywhere. */
  private static void tiff(Reading reading) {
    reading.order(reading.one() == 'I' ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
    reading.goTo(4);
    var seen = new HashSet<Long>();
    var pieces = 0L;
    for (var page = reading.four(); page != 0; page = reading.four()) {
      if (!seen.add(page)) {
        // They go round and round.
        throw new RefusedException(Why.DAMAGED);
      }
      if (seen.size() > MOST_PAGES) {
        throw new RefusedException(Why.TOO_MUCH);
      }
      var fields = reading.goTo(page).two();
      var width = 0L;
      var height = 0L;
      var lists = new HashMap<Integer, Numbers>();
      for (var field = 0; field < fields; field++) {
        var tag = reading.two();
        var type = reading.two();
        var count = reading.four();
        var place = reading.at();
        // 3 is a number of two bytes, and 4 one of four.
        var value = type == 3 ? reading.two() : reading.four();
        reading.goTo(place + 4);
        if (tag == 256) {
          width = value;
        } else if (tag == 257) {
          height = value;
        } else if (tag == STRIPS || tag == STRIP_LENGTHS || tag == TILES || tag == TILE_LENGTHS) {
          lists.put(tag, Numbers.of(reading, type, count, place));
        }
      }
      var next = reading.at();
      checkDots(width, height);
      pieces += checkPieces(reading, lists, STRIPS, STRIP_LENGTHS);
      pieces += checkPieces(reading, lists, TILES, TILE_LENGTHS);
      if (pieces > MOST_PIECES) {
        throw new RefusedException(Why.TOO_MUCH);
      }
      reading.goTo(next);
    }
    if (seen.isEmpty()) {
      throw new RefusedException(Why.DAMAGED);
    }
  }

  /**
   * A list of a page.
   *
   * @param size of each number, in bytes
   */
  private record Numbers(int size, long count, long place) {

    /** They stand in the place of the field itself when there is room for all of them. */
    static Numbers of(Reading reading, int type, long count, long place) {
      if (type != 3 && type != 4 || count > MOST_PIECES) {
        throw new RefusedException(count > MOST_PIECES ? Why.TOO_MUCH : Why.DAMAGED);
      }
      var size = type == 3 ? 2 : 4;
      var isHere = count * size <= 4;
      var from = isHere ? place : reading.goTo(place).four();
      reading.goTo(place + 4);
      return new Numbers(size, count, from);
    }

    long[] read(Reading reading, long from) {
      var some = new long[(int) Math.min(PIECES_AT_ONCE, count - from)];
      reading.goTo(place + from * size);
      for (var at = 0; at < some.length; at++) {
        some[at] = size == 2 ? reading.two() : reading.four();
      }
      return some;
    }
  }

  /** Every piece lies in the file. Otherwise it was cut off. Gives how many there are. */
  private static long checkPieces(
      Reading reading, Map<Integer, Numbers> lists, int places, int lengths) {
    var place = lists.get(places);
    var length = lists.get(lengths);
    if (place == null && length == null) {
      return 0;
    }
    if (place == null || length == null || place.count() != length.count()) {
      throw new RefusedException(Why.DAMAGED);
    }
    for (var from = 0L; from < place.count(); from += PIECES_AT_ONCE) {
      var begins = place.read(reading, from);
      var sizes = length.read(reading, from);
      for (var at = 0; at < begins.length; at++) {
        if (begins[at] + sizes[at] > reading.size()) {
          throw new RefusedException(Why.DAMAGED);
        }
      }
    }
    return place.count();
  }
}
