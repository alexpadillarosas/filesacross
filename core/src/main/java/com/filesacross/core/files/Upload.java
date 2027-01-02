package com.filesacross.core.files;

import com.filesacross.core.files.IncomingFiles.Purpose;
import java.util.List;
import java.util.SortedMap;
import java.util.UUID;

/** One file that somebody sends, as a transaction found it. */
public final class Upload {

  /**
   * What the pages may know of it.
   *
   * @param modified when the file was last changed, as the browser said it, in milliseconds
   * @param purpose what it was sent for
   * @param compared what came of comparing it, or null until then
   * @param begun the numbers of the parts that were signed. Whether they arrived, only the store
   *     knows
   */
  public record Shown(
      UUID id,
      String name,
      long size,
      long modified,
      int partSize,
      IncomingState state,
      Purpose purpose,
      Compared compared,
      List<Integer> begun) {

    /** Whether it goes on only because somebody said that it is about the right person. */
    public boolean isConfirmed() {
      return state == IncomingState.CLEARED
          && purpose == Purpose.RECORD
          && compared != null
          && compared != Compared.MATCHED;
    }

    /** What the end of its name says. Nothing was ever begun without one that we know. */
    public FileKind kind() {
      return FileKind.of(name).orElseThrow();
    }

    /** Never the name, because this can get into a log. */
    @Override
    public String toString() {
      return "Upload " + id + " " + state;
    }
  }

  private final Shown shown;
  private final UUID storedName;
  private final String uploadId;
  private final int signedParts;
  private final SortedMap<Integer, byte[]> checksums;

  Upload(
      Shown shown,
      UUID storedName,
      String uploadId,
      int signedParts,
      SortedMap<Integer, byte[]> checksums) {
    this.shown = shown;
    this.storedName = storedName;
    this.uploadId = uploadId;
    this.signedParts = signedParts;
    this.checksums = checksums;
  }

  public Shown shown() {
    return shown;
  }

  public UUID id() {
    return shown.id();
  }

  public IncomingState state() {
    return shown.state();
  }

  UUID storedName() {
    return storedName;
  }

  /** Null until the store has heard of it. */
  String uploadId() {
    return uploadId;
  }

  int signedParts() {
    return signedParts;
  }

  /** SHA-256 of each part that was signed. */
  SortedMap<Integer, byte[]> checksums() {
    return checksums;
  }

  int partCount() {
    return PartPlan.count(shown.size(), shown.partSize());
  }

  int length(int number) {
    return PartPlan.length(shown.size(), shown.partSize(), number);
  }

  /** Neither the name nor the ID of the upload. */
  @Override
  public String toString() {
    return shown.toString();
  }
}
