package com.filesacross.core.files;

import java.time.Duration;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * Where the files lie that a practice received, and beside it those that were blocked. Only {@link
 * ReleasedFiles}, {@link BlockedFiles} and {@link RemovalWork} use it, and never inside a
 * transaction. Nothing here can read a file or say what is in one: a browser gets it from the store
 * itself. Each of these throws a {@link com.filesacross.core.TemporarilyUnavailableException} when
 * it doesn't know that it worked.
 */
public interface RecordStore {

  enum Copied {
    /** Exactly this file lies there now, under the same name. */
    YES,
    /** Where it arrived, there is another one by now, or one of another size. */
    CHANGED,
    /** Where it arrived, there is none. */
    GONE
  }

  /**
   * Copies one file from the store in which it arrived. Repeating it is safe. After anything but
   * {@link Copied#YES}, or when nobody knows, something can lie there all the same.
   *
   * @param tag which object was scanned
   */
  Copied copy(UUID name, String tag, long size);

  /**
   * How large the file is that lies there under this name. Nothing when there is none. It says
   * nothing about what is in it.
   */
  OptionalLong find(UUID name);

  /**
   * Where a browser can begin to get one file, for 60 seconds from now on. It is always saved, and
   * never shown. Whoever has the address needs nothing else, so it is a secret.
   */
  record Link(String address) {

    /** Nothing of it. */
    @Override
    public String toString() {
      return "A link to a received file";
    }
  }

  /**
   * Looks first whether the file is there and can be read, because a browser that gets an error
   * from the store would show that in place of our page.
   *
   * @return nothing when there is none of this size
   */
  Optional<Link> link(UUID name, long size, SavedAs savedAs);

  /**
   * Moves a file to the store of blocked files, from where nobody can get it, and deletes what is
   * left where it arrived. So a link that was given out before finds nothing any more. Repeating it
   * is safe, also when the file was moved before.
   */
  void lock(UUID name);

  /**
   * Afterwards no such file is there, also when none was before, and none among the blocked files.
   */
  void remove(UUID name);

  /** One question never takes longer, with the wait for a place. */
  Duration longest();
}
