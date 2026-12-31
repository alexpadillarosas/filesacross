package com.filesacross.transfers.requests;

import com.filesacross.core.files.IncomingFiles.Limits;
import com.filesacross.core.files.Upload;
import java.time.Instant;
import java.util.List;

/**
 * What an Old Practice sees of the files that it sends for one Request: those that it added so far,
 * or what it sent. It is the same for everybody who has the Request open.
 *
 * @param isOpen whether files can be added, removed and sent now
 * @param sent null while nothing is sent
 */
public record ShownDelivery(boolean isOpen, List<Upload.Shown> files, Sent sent, Limits limits) {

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
