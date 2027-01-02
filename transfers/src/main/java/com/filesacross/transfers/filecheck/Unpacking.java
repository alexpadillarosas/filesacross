package com.filesacross.transfers.filecheck;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Where what comes out of a file lies while it is looked at, and how much that was so far. The
 * names there are numbers: one from inside a file never becomes a name on the disk.
 */
final class Unpacking {

  /**
   * After so much, what was written goes to the disk before more is. What waits for that counts for
   * the 256 MB of the unit, and the system slows down a program whose share is full of it: a check
   * that takes seconds then takes minutes, until its time is over.
   */
  private static final int AT_ONCE = 8 << 20;

  private final Path folder;
  private final Limits limits;
  private long bytes;
  private int files;
  private int names;

  Unpacking(Path folder, Limits limits) {
    this.folder = folder;
    this.limits = limits;
  }

  /** One more file is inside, also an empty one, a folder, or one that nobody unpacks. */
  void countFile() {
    if (++files > limits.files()) {
      throw new RefusedException(Why.TOO_MUCH);
    }
  }

  void countBytes(long count) {
    bytes += count;
    if (bytes > limits.bytes()) {
      throw new RefusedException(Why.TOO_MUCH);
    }
  }

  Piece begin() {
    var path = folder.resolve(Integer.toString(++names));
    try {
      return new Piece(
          path, FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE));
    } catch (IOException _) {
      throw new DiskException();
    }
  }

  /**
   * Whether something failed because the disk is full, and not because of the file. Then PDFBox
   * says the same as for a damaged one.
   */
  boolean isDiskFull() {
    try {
      return Files.getFileStore(folder).getUsableSpace() < 64L << 20;
    } catch (IOException _) {
      return true;
    }
  }

  /** One file that comes out. It is gone when this is closed. */
  final class Piece implements AutoCloseable {

    private final Path path;
    private final FileChannel out;
    private int waiting;

    private Piece(Path path, FileChannel out) {
      this.path = path;
      this.out = out;
    }

    /** Counted here, before it is written. */
    void write(byte[] from, int count) {
      countBytes(count);
      try {
        var rest = ByteBuffer.wrap(from, 0, count);
        while (rest.hasRemaining()) {
          out.write(rest);
        }
        waiting += count;
        if (waiting >= AT_ONCE) {
          out.force(false);
          waiting = 0;
        }
      } catch (IOException _) {
        throw new DiskException();
      }
    }

    /** All of it is there. */
    Path finish() {
      try {
        out.close();
      } catch (IOException _) {
        throw new DiskException();
      }
      return path;
    }

    @Override
    public void close() {
      try {
        out.close();
        Files.delete(path);
      } catch (IOException _) {
        throw new DiskException();
      }
    }
  }
}
