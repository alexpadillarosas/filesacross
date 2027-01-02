package com.filesacross.core.files;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import java.util.UUID;

/**
 * The scans of forms on paper: where they arrive, and where one stays that Staff confirmed. Only
 * {@link Scans} uses it, and never inside a transaction. No whole file is ever in the memory of
 * this server. Each of these throws a {@link com.filesacross.core.TemporarilyUnavailableException}
 * when it doesn't know that it worked.
 */
public interface ScanStore {

  /**
   * @param hash SHA-256
   */
  record Sum(byte[] hash, int size) {}

  /**
   * One file on its way out. Whoever gets it closes it, however that ends. It also ends by itself
   * after a time, so that nobody who reads slowly keeps its place.
   */
  interface Content extends Closeable {

    /** How many bytes come. Fewer mean that it broke off. */
    int size();

    InputStream stream() throws IOException;

    @Override
    void close();
  }

  /**
   * What lies where scans arrive. Nothing when it isn't this object, or none at all.
   *
   * @param tag which object was scanned
   */
  Optional<Sum> sum(UUID name, String tag);

  /**
   * Copies exactly these bytes to where Signed Forms stay. They never take the place of a file that
   * is there.
   *
   * @param copy the name of the new one
   */
  void keep(UUID name, String tag, UUID copy, Sum sum);

  /**
   * The same file as {@link #sum}.
   *
   * @param most a longer one isn't given
   * @param ended runs when this is over and its place is free again, also without an answer. It can
   *     run more than once
   */
  Optional<Content> arrived(UUID name, String tag, int most, Runnable ended);

  /**
   * One that stays. All of it is compared before the first byte comes. Nothing when it is another
   * one by now, or gone.
   *
   * @param ended as above
   */
  Optional<Content> kept(UUID copy, Sum sum, Runnable ended);
}
