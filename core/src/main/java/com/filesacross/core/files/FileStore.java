package com.filesacross.core.files;

import com.filesacross.core.files.FilePurpose.Place;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * Where the content of files lies. Only {@link FileVault} uses it, and never inside a transaction,
 * because it can be slow. Each of these throws a {@link
 * com.filesacross.core.TemporarilyUnavailableException} when it doesn't know that it worked.
 */
public interface FileStore {

  /** How long a lock lasts. Whoever wants it longer repeats it in time. */
  Duration LOCKED = Duration.ofDays(35);

  /** A new file. It never takes the place of one that is there. */
  void add(Place place, UUID name, byte[] content);

  /**
   * Nothing when no such file is there.
   *
   * @param most how many bytes are wanted. Of a longer file, there is at least one more
   */
  Optional<byte[]> read(Place place, UUID name, int most);

  /**
   * From now on for {@link #LOCKED}, nobody can remove this file for good, whoever asks. Repeating
   * it moves the end on, and never back.
   */
  void lock(Place place, UUID name);

  /** Afterwards no such file is there, also when none was before. */
  void remove(Place place, UUID name);
}
