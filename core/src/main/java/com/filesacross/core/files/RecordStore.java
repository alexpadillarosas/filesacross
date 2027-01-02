package com.filesacross.core.files;

import java.time.Duration;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * Where the files lie that a practice received. Only {@link ReleasedFiles} and {@link RemovalWork}
 * use it, and never inside a transaction. Nothing here can read a file or say what is in one. Each
 * of these throws a {@link com.filesacross.core.TemporarilyUnavailableException} when it doesn't
 * know that it worked.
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

  /** Afterwards no such file is there, also when none was before. */
  void remove(UUID name);

  /** One question never takes longer, with the wait for a place. */
  Duration longest();
}
