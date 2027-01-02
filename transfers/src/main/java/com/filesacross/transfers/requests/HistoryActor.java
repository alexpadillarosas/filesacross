package com.filesacross.transfers.requests;

import com.filesacross.core.history.HistoryEntry;

/** Who did something, as the people of the practice may know it. */
public enum HistoryActor {
  PERSON,
  /** Somebody signed in who belongs to no practice, or to another one. */
  PERSON_OUTSIDE,
  VISITOR,
  SERVER_COMMAND,
  /** Nobody: a time was over. */
  JOB,
  /** FilesAcross, who acted in the practice. It can't see the Request, but ends codes to sign. */
  SUPPORT;

  /** Null for a kind that only a later release knows. */
  static HistoryActor of(HistoryEntry entry) {
    return switch (entry.actor()) {
      case PERSON -> entry.isOfPractice() ? PERSON : PERSON_OUTSIDE;
      case VISITOR -> VISITOR;
      case SERVER_COMMAND -> SERVER_COMMAND;
      case JOB -> JOB;
      case SUPPORT -> SUPPORT;
      case null -> null;
    };
  }
}
