package com.filesacross.transfers.requests;

import com.filesacross.core.files.IncomingFiles.Limits;
import com.filesacross.core.files.RefusedFiles;
import com.filesacross.core.files.Upload;
import com.filesacross.core.files.Wanted;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * What an Old Practice sees of the files that it sends for one Request: those that it added so far,
 * or what it sent. It is the same for everybody who has the Request open.
 *
 * @param isOpen whether files can be added, removed and sent now
 * @param isFinishing whether the time of the link is over. Then no file can be added or replaced
 * @param late those of the files whose checks take longer than usual
 * @param refused those that weren't accepted, which are none of the files any more
 * @param sent null while nothing is sent
 * @param returned why it was sent before and isn't any more, or null
 * @param answerBy until when somebody can say what to do about those that weren't accepted. Null
 *     when nothing is sent or nothing is asked
 * @param keptUntil when the first of the files is deleted that aren't sent, or null without one
 * @param adding what belongs to a link that is only for adding missing files, or null for every
 *     other one
 */
public record ShownDelivery(
    boolean isOpen,
    boolean isFinishing,
    List<Upload.Shown> files,
    Set<UUID> late,
    List<RefusedFiles.Shown> refused,
    Sent sent,
    ReturnedWhy returned,
    Instant answerBy,
    Instant keptUntil,
    Limits limits,
    Adding adding) {

  /**
   * @param senderName as whoever sent it wrote it
   */
  public record Sent(Instant at, String senderName, DeliveryKind kind) {

    /** Never the name, because this can get into a log. */
    @Override
    public String toString() {
      return "Sent " + at + " " + kind;
    }
  }

  /**
   * What the practice got with this link, and what was left out of it. Only for reading, so nothing
   * here names a file to the server.
   *
   * @param until the last time to add something
   * @param sent the first one first
   * @param leftOut those that make the Record incomplete
   * @param isFull whether so much was added with this link that nothing else can be
   * @param patient whom the files are about
   */
  public record Adding(
      LastTime until,
      List<SentFile> sent,
      List<RefusedFiles.Shown> leftOut,
      boolean isFull,
      Wanted patient) {

    /** No name, as above. */
    @Override
    public String toString() {
      return "Adding until " + until;
    }
  }

  /**
   * @param at when somebody pressed "Send records"
   */
  public record SentFile(String name, long size, Instant at) {

    /** As above. */
    @Override
    public String toString() {
      return "Sent at " + at;
    }
  }
}
