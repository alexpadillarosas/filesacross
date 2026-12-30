package com.filesacross.transfers.requests;

import java.time.Instant;
import java.util.UUID;

/**
 * What somebody of the practice wrote about a Request, for the people of the practice only. It
 * belongs in no History, email, log or list, and in no answer to anybody else.
 *
 * @param author the name of whoever wrote it, also of somebody who left. Null without one
 */
public record Note(UUID id, String author, String text, Instant at) {

  /** Never the text, because this can get into a log. */
  @Override
  public String toString() {
    return "Note " + id + " at " + at;
  }
}
