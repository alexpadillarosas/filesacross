package com.filesacross.transfers.requests;

import java.util.List;
import java.util.stream.Stream;

/** What an Old Practice can answer when it doesn't send the Record (FR-18). */
public enum AnswerKind {
  /** With the upload. The link still works. */
  NEEDS_HELP(Status.CANNOT_UPLOAD),
  /** For example about who may sign for a child. The link still works. */
  PHONE_FIRST(Status.CANNOT_UPLOAD),
  /** It ends the link, as the next one. */
  NOT_A_PATIENT(Status.REFUSED),
  CANNOT_SEND(Status.REFUSED);

  private final Status status;

  AnswerKind(Status status) {
    this.status = status;
  }

  /** The status that the Request gets with it. */
  public Status status() {
    return status;
  }

  /**
   * What can be answered now. Only {@link StatusTable} decides it, and the page offers just these.
   *
   * <p>D-21 and D-54, open: whoever asked for help or a call can't refuse afterwards, until Staff
   * press "Resume". To allow it, the table of statuses gets that change, here and in the database,
   * and nothing else must be different.
   *
   * @param now null when only a later release knows it
   */
  static List<AnswerKind> possibleAt(Status now) {
    return Stream.of(values())
        .filter(kind -> now != null && StatusTable.allows(now, kind.status, null))
        .toList();
  }
}
