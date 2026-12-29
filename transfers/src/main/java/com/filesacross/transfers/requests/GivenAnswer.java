package com.filesacross.transfers.requests;

import java.time.Instant;
import java.util.UUID;

/**
 * What an Old Practice answered.
 *
 * @param kind null when only a later release knows it
 * @param reason in its own words, or null. Only for the page of the Request: it belongs in no
 *     History, email, log or list, and it never goes back to a visitor
 */
public record GivenAnswer(UUID id, AnswerKind kind, String reason, Instant at) {

  /** Never the reason, because this can get into a log. */
  @Override
  public String toString() {
    return "GivenAnswer " + id + " " + kind + " at " + at;
  }
}
