package com.filesacross.transfers.filecheck;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Numbers and pieces of a file, from any place in it. Whatever would be behind its end means that
 * it is damaged.
 */
final class Reading implements Closeable {

  private static final int AT_ONCE = 1 << 15;

  private final FileChannel channel;
  private final long size;
  private final ByteBuffer kept = ByteBuffer.allocate(AT_ONCE);

  /** Where {@link #kept} begins in the file, and where the next byte is read. */
  private long start;

  private long at;

  private Reading(FileChannel channel, long size) {
    this.channel = channel;
    this.size = size;
    kept.limit(0);
  }

  static Reading of(Path file) {
    try {
      return new Reading(FileChannel.open(file, StandardOpenOption.READ), Files.size(file));
    } catch (IOException _) {
      throw new DiskException();
    }
  }

  static byte[] beginning(Path file) {
    try (var reading = of(file)) {
      return reading.bytes((int) Math.min(Kind.BEGINNING, reading.size()));
    }
  }

  long size() {
    return size;
  }

  long at() {
    return at;
  }

  long left() {
    return size - at;
  }

  Reading goTo(long place) {
    if (place < 0 || place > size) {
      throw new RefusedException(Why.DAMAGED);
    }
    at = place;
    return this;
  }

  void skip(long count) {
    goTo(count < 0 ? -1 : Math.addExact(at, count));
  }

  void order(ByteOrder order) {
    kept.order(order);
  }

  int one() {
    need(1);
    var one = kept.get((int) (at - start)) & 0xff;
    at++;
    return one;
  }

  /** Two bytes, without a sign, as the next one. */
  int two() {
    need(2);
    var two = kept.getShort((int) (at - start)) & 0xffff;
    at += 2;
    return two;
  }

  long four() {
    need(4);
    var four = kept.getInt((int) (at - start)) & 0xffffffffL;
    at += 4;
    return four;
  }

  /** No file is so long that the first bit would count. */
  long eight() {
    need(8);
    var eight = kept.getLong((int) (at - start));
    at += 8;
    if (eight < 0) {
      throw new RefusedException(Why.DAMAGED);
    }
    return eight;
  }

  byte[] bytes(int count) {
    if (count < 0 || count > left()) {
      throw new RefusedException(Why.DAMAGED);
    }
    var bytes = new byte[count];
    var done = 0;
    while (done < count) {
      need(1);
      var from = (int) (at - start);
      var part = Math.min(count - done, kept.limit() - from);
      kept.get(from, bytes, done, part);
      done += part;
      at += part;
    }
    return bytes;
  }

  /** The next bytes, and never one more. It reads on from here. */
  InputStream part(long count) {
    if (count < 0 || count > left()) {
      throw new RefusedException(Why.DAMAGED);
    }
    var end = at + count;
    return new InputStream() {
      @Override
      public int read() {
        return at < end ? one() : -1;
      }

      @Override
      public int read(byte[] into, int from, int most) {
        if (most == 0) {
          return 0;
        }
        if (at >= end) {
          return -1;
        }
        need(1);
        var place = (int) (at - start);
        var part = (int) Math.min(Math.min(most, end - at), kept.limit() - place);
        kept.get(place, into, from, part);
        at += part;
        return part;
      }
    };
  }

  /** So many bytes from here on are in {@link #kept}. */
  private void need(int count) {
    if (count > left()) {
      throw new RefusedException(Why.DAMAGED);
    }
    if (at >= start && at + count <= start + kept.limit()) {
      return;
    }
    start = at;
    kept.clear();
    try {
      while (kept.position() < count) {
        if (channel.read(kept, start + kept.position()) < 0) {
          throw new DiskException();
        }
      }
    } catch (IOException _) {
      kept.limit(0);
      throw new DiskException();
    }
    kept.flip();
  }

  @Override
  public void close() {
    try {
      channel.close();
    } catch (IOException _) {
      throw new DiskException();
    }
  }
}
