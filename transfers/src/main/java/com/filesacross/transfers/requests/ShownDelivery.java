package com.filesacross.transfers.requests;

import com.filesacross.core.files.IncomingFiles.Limits;
import com.filesacross.core.files.RefusedFiles;
import com.filesacross.core.files.Upload;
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
    Limits limits) {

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
}
