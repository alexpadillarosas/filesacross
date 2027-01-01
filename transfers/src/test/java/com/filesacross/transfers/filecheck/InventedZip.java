package com.filesacross.transfers.filecheck;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * Writes a ZIP byte by byte, so that a test can make each part of it say something wrong. Without a
 * change it is a right one.
 */
final class InventedZip {

  /** One file, and what the ZIP says about it in its two places. */
  static final class Entry {
    byte[] name;
    byte[] nameInside;
    byte[] content;
    byte[] more = {};
    byte[] moreInside = {};

    /** Instead of what its way makes of the content. */
    byte[] packed;

    /** Behind the packed content, and counted as a part of it. */
    byte[] behindPacked = {};

    /** Which disk it is on. */
    int disk;

    int way = 8;
    int flags;
    int system;
    long rights;
    Long sizeInIndex;
    Long sizeInside;
    Long packedInIndex;
    Long sumInIndex;
    Integer place;
    boolean isSizeAfter;

    Entry(String name, byte[] content) {
      this.name = name.getBytes(UTF_8);
      this.nameInside = this.name;
      this.content = content;
    }
  }

  final List<Entry> entries = new ArrayList<>();
  byte[] before = {};
  byte[] between = {};
  byte[] behind = {};
  byte[] comment = {};
  Integer count;
  boolean isLong;

  /** What the comment says about its length, or what it is. */
  Integer commentLength;

  // What the short numbers say beside the long ones. Otherwise they say that those are right.
  Integer shortCount;
  Integer shortStart;
  int disk;

  static InventedZip of(String name, byte[] content) {
    var zip = new InventedZip();
    zip.entries.add(new Entry(name, content));
    return zip;
  }

  InventedZip and(String name, byte[] content) {
    entries.add(new Entry(name, content));
    return this;
  }

  Entry first() {
    return entries.getFirst();
  }

  byte[] bytes() {
    var out = new ByteArrayOutputStream();
    var index = new ByteArrayOutputStream();
    out.writeBytes(before);
    for (var entry : entries) {
      var place = entry.place == null ? out.size() : entry.place;
      var sum = new CRC32();
      sum.update(entry.content);
      var packed =
          entry.packed != null
              ? entry.packed
              : entry.way == 8 ? deflate(entry.content) : entry.content;
      packed = joined(packed, entry.behindPacked);
      var flags = entry.flags | (entry.isSizeAfter ? 8 : 0);
      long size = entry.content.length;
      var isAfter = entry.isSizeAfter;
      out.writeBytes(
          little(30)
              .putInt(0x04034b50)
              .putShort((short) 20)
              .putShort((short) flags)
              .putShort((short) entry.way)
              .putInt(0)
              .putInt(isAfter ? 0 : (int) sum.getValue())
              .putInt(isAfter ? 0 : packed.length)
              .putInt(isAfter ? 0 : (int) (entry.sizeInside == null ? size : entry.sizeInside))
              .putShort((short) entry.nameInside.length)
              .putShort((short) entry.moreInside.length)
              .array());
      out.writeBytes(entry.nameInside);
      out.writeBytes(entry.moreInside);
      out.writeBytes(packed);
      if (isAfter) {
        out.writeBytes(
            little(16)
                .putInt(0x08074b50)
                .putInt((int) sum.getValue())
                .putInt(packed.length)
                .putInt((int) size)
                .array());
      }
      out.writeBytes(between);
      index.writeBytes(
          little(46)
              .putInt(0x02014b50)
              .put((byte) 20)
              .put((byte) entry.system)
              .putShort((short) 20)
              .putShort((short) flags)
              .putShort((short) entry.way)
              .putInt(0)
              .putInt((int) (entry.sumInIndex == null ? sum.getValue() : entry.sumInIndex))
              .putInt((int) (entry.packedInIndex == null ? packed.length : entry.packedInIndex))
              .putInt((int) (entry.sizeInIndex == null ? size : entry.sizeInIndex))
              .putShort((short) entry.name.length)
              .putShort((short) entry.more.length)
              .putShort((short) 0)
              .putShort((short) entry.disk)
              .putShort((short) 0)
              .putInt((int) entry.rights)
              .putInt(place)
              .array());
      index.writeBytes(entry.name);
      index.writeBytes(entry.more);
    }
    var start = out.size();
    var files = count == null ? entries.size() : count;
    out.writeBytes(index.toByteArray());
    if (isLong) {
      var end = out.size();
      out.writeBytes(
          little(76)
              .putInt(0x06064b50)
              .putLong(44)
              .putShort((short) 45)
              .putShort((short) 45)
              .putInt(0)
              .putInt(0)
              .putLong(files)
              .putLong(files)
              .putLong(index.size())
              .putLong(start)
              .putInt(0x07064b50)
              .putInt(0)
              .putLong(end)
              .putInt(1)
              .array());
    }
    out.writeBytes(
        little(22)
            .putInt(0x06054b50)
            .putShort((short) disk)
            .putShort((short) 0)
            .putShort((short) (shortCount != null ? shortCount : isLong ? -1 : files))
            .putShort((short) (shortCount != null ? shortCount : isLong ? -1 : files))
            .putInt(isLong ? -1 : index.size())
            .putInt(shortStart != null ? shortStart : isLong ? -1 : start)
            .putShort((short) (commentLength != null ? commentLength : comment.length))
            .array());
    out.writeBytes(comment);
    out.writeBytes(behind);
    return out.toByteArray();
  }

  private static byte[] joined(byte[] one, byte[] other) {
    var both = new ByteArrayOutputStream();
    both.writeBytes(one);
    both.writeBytes(other);
    return both.toByteArray();
  }

  private static ByteBuffer little(int length) {
    return ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
  }

  private static byte[] deflate(byte[] content) {
    var deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
    try {
      deflater.setInput(content);
      deflater.finish();
      var out = new ByteArrayOutputStream();
      var buffer = new byte[1 << 13];
      while (!deflater.finished()) {
        out.write(buffer, 0, deflater.deflate(buffer));
      }
      return out.toByteArray();
    } finally {
      deflater.end();
    }
  }
}
