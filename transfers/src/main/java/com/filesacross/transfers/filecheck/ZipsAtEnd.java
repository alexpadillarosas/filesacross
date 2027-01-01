package com.filesacross.transfers.filecheck;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * What a program for ZIPs would find in a file of another kind. Such programs look for the end
 * first, so a picture or a PDF can be a ZIP at the same time. Some want the comment to be exactly
 * as long as it says, and others only the index in its place. Four bytes alone are found by chance.
 *
 * <p>A PDF can hold a ZIP as it is, near its end, and that is one of its attached files. It is
 * looked into like all of them, so whoever opens it finds nothing new.
 */
final class ZipsAtEnd {

  private static final int END_LENGTH = 22;
  private static final int LONGEST_COMMENT = 0xffff;
  private static final long INDEXED = 0x02014b50L;
  private static final long LONG_PLACE = 0x07064b50L;
  private static final int LONG_PLACE_LENGTH = 20;

  private record Part(long from, long to) {}

  private final Path file;
  private final List<Part> perhapsAttached = new ArrayList<>();
  private boolean isAnother;

  private ZipsAtEnd(Path file) {
    this.file = file;
  }

  static ZipsAtEnd of(Path file) {
    var found = new ZipsAtEnd(file);
    found.look();
    return found;
  }

  private void look() {
    try (var reading = Reading.of(file)) {
      reading.order(ByteOrder.LITTLE_ENDIAN);
      var length = (int) Math.min(reading.size(), END_LENGTH + LONGEST_COMMENT);
      var end = reading.goTo(reading.size() - length).bytes(length);
      for (var at = length - END_LENGTH; at >= 0; at--) {
        if (end[at] == 'P' && end[at + 1] == 'K' && end[at + 2] == 5 && end[at + 3] == 6) {
          lookAt(reading, reading.size() - length + at);
        }
      }
    }
  }

  private void lookAt(Reading reading, long end) {
    var length = reading.goTo(end + 12).four();
    var place = reading.four();
    var last = end + END_LENGTH + reading.two();
    var isLong = end >= LONG_PLACE_LENGTH && isMark(reading, end - LONG_PLACE_LENGTH, LONG_PLACE);
    if (last == reading.size()
        || isLong
        || length > 0 && place + length <= end && isMark(reading, place, INDEXED)) {
      isAnother = true;
    } else if (length > 0 && isMark(reading, end - length, INDEXED)) {
      // As for a ZIP with something before it.
      perhapsAttached.add(new Part(end - length - place, last));
    }
  }

  private static boolean isMark(Reading reading, long place, long mark) {
    return place >= 0 && place + 4 <= reading.size() && reading.goTo(place).four() == mark;
  }

  boolean areThere() {
    return isAnother || !perhapsAttached.isEmpty();
  }

  /** Whether one of them can't be an attached file, whatever is attached. */
  boolean areOthers() {
    return isAnother;
  }

  /** This attached file was looked into, and accepted. */
  void accept(Path attached) {
    try {
      var size = Files.size(attached);
      for (var part : List.copyOf(perhapsAttached)) {
        if (part.from() >= 0 && part.to() - part.from() == size && isSame(part, attached)) {
          // And with it those that it holds.
          perhapsAttached.removeIf(one -> one.from() >= part.from() && one.to() <= part.to());
        }
      }
    } catch (IOException _) {
      throw new DiskException();
    }
  }

  private boolean isSame(Part part, Path attached) throws IOException {
    try (var reading = Reading.of(file);
        InputStream other = new BufferedInputStream(Files.newInputStream(attached), 1 << 16)) {
      reading.goTo(part.from());
      while (reading.at() < part.to()) {
        if (reading.one() != other.read()) {
          return false;
        }
      }
      return true;
    }
  }
}
