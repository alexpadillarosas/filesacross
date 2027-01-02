package com.filesacross.transfers.requests;

import com.filesacross.core.files.AddedFile.Why;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What came of anything that an Old Practice does with its files. Only the first six did something,
 * or found it done.
 */
public sealed interface UploadResult {

  record Shown(ShownDelivery delivery) implements UploadResult {}

  /** The file can be sent now. */
  record Added(UUID file) implements UploadResult {}

  /**
   * The same file goes on.
   *
   * @param isWhole whether everything has arrived already
   * @param arrived the numbers of the parts that the store has, unless it is whole
   */
  record Continued(boolean isWhole, List<Integer> arrived) implements UploadResult {}

  /**
   * One part can be sent for a few minutes.
   *
   * @param address a secret
   */
  record Signed(String address) implements UploadResult {

    @Override
    public String toString() {
      return "Signed";
    }
  }

  record Done() implements UploadResult {}

  /** Files can't be sent at all yet. */
  record Off() implements UploadResult {}

  /** The Request isn't open in this browser any more, whatever the reason. */
  record NotOpen() implements UploadResult {}

  /** The file isn't one of this Request, or it was removed. The two look the same. */
  record NoSuchFile() implements UploadResult {}

  /** The Request went on, so no file can be added or removed now. */
  record Closed() implements UploadResult {}

  record Refused(Why why) implements UploadResult {}

  record Limit(Instant nextAt) implements UploadResult {}

  /** The parts of this file were signed so often that only removing it helps. */
  record TooOften() implements UploadResult {}

  /** This is another file than the one that was begun. */
  record OtherFile() implements UploadResult {}

  record PartsMissing(List<Integer> numbers) implements UploadResult {}

  /** The page showed other files than there are. Nothing was sent. */
  record FilesChanged() implements UploadResult {}

  /** One of them wasn't accepted, and nobody said yet what to do about it. As above. */
  record FilesRefused() implements UploadResult {}

  /** About one of them, somebody must say whose it is first. As above. */
  record FilesWaiting() implements UploadResult {}

  /** Somebody else said something else about it before, and that counts. */
  record Answered() implements UploadResult {}

  /** Without this one, nothing would be left to send. */
  record LastFile() implements UploadResult {}

  /** One of them hasn't arrived yet. As above. */
  record NotReady() implements UploadResult {}

  record NameMissing() implements UploadResult {}

  record NameTooLong() implements UploadResult {}

  /** Nobody said what it is that they send. */
  record KindMissing() implements UploadResult {}
}
