package com.filesacross.core.files;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Where browsers send files to, part by part, without going through this server. Only {@link
 * IncomingFiles} uses it, and never inside a transaction. It can neither read a file nor say what
 * is in one. Each of these throws a {@link com.filesacross.core.TemporarilyUnavailableException}
 * when it doesn't know that it worked.
 *
 * <p>The IDs of uploads and the signed addresses are secrets. Neither is ever in a log.
 */
public interface UploadStore {

  /**
   * A part that has arrived whole.
   *
   * @param tag names this content in this store
   * @param checksum SHA-256
   */
  record StoredPart(int number, long size, String tag, byte[] checksum) {}

  /**
   * @param tag as above, for the whole file
   */
  record StoredFile(long size, String tag) {}

  /**
   * Gives the ID of the upload. Two for the same name are possible, and {@link #cancel} ends all.
   */
  String start(UUID name);

  /**
   * An address to which a browser can send exactly this part of this upload, with this length and
   * this content, for 5 minutes.
   *
   * @param number from 1 on
   * @param checksum SHA-256. The browser must send it too, and the store compares it
   */
  String sign(UUID name, String upload, int number, int length, byte[] checksum);

  /** Those that have arrived. Nothing when there is no such upload, or not any more. */
  Optional<List<StoredPart>> parts(UUID name, String upload);

  /**
   * Makes one file of them.
   *
   * @return false when there is no such upload. Then {@link #find} says whether it was done before
   */
  boolean complete(UUID name, String upload, List<StoredPart> parts);

  /** Nothing when there is no such file. One that is still being uploaded is none. */
  Optional<StoredFile> find(UUID name);

  /**
   * Afterwards nothing of this name is there, neither a file nor an unfinished upload.
   *
   * @param upload the one that is known, or null. It is ended also when the store doesn't name it
   *     any more, because a part of it can still have arrived
   */
  void cancel(UUID name, String upload);
}
