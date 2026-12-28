package com.filesacross.core.history;

import java.util.UUID;

/** Who did it. A person is only an ID. */
public record Actor(Kind kind, UUID personId) {

  public enum Kind {
    PERSON,
    /** Somebody who isn't signed in. */
    VISITOR,
    /** The private command on the server. */
    SERVER_COMMAND,
    /** The server by itself, because a time was over. */
    JOB,
    /**
     * The Super Admin, who helps a practice with its settings and accounts. What that practice
     * reads never says who it was.
     */
    SUPPORT
  }

  public static final Actor VISITOR = new Actor(Kind.VISITOR, null);
  public static final Actor SERVER_COMMAND = new Actor(Kind.SERVER_COMMAND, null);

  public static final Actor JOB = new Actor(Kind.JOB, null);

  public static Actor person(UUID id) {
    return new Actor(Kind.PERSON, id);
  }

  public static Actor support(UUID id) {
    return new Actor(Kind.SUPPORT, id);
  }
}
