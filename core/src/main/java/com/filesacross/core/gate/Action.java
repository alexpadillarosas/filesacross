package com.filesacross.core.gate;

/** Everything that can be done, and who may do it. */
public enum Action {
  SEE_SYSTEM_STATUS(Who.ANYONE),
  /** With the link of the private command, which is checked too. */
  SET_UP_OWN_ACCOUNT(Who.ANYONE),
  SIGN_IN(Who.ANYONE),
  SEE_OWN_SESSION(Who.SUPER_ADMIN),
  SIGN_OUT(Who.SUPER_ADMIN),
  CREATE_SUPER_ADMIN(Who.SERVER_COMMAND),
  RESET_SUPER_ADMIN(Who.SERVER_COMMAND);

  public enum Who {
    /** Visitors and signed-in people. */
    ANYONE,
    SUPER_ADMIN,
    SERVER_COMMAND
  }

  private final Who who;

  Action(Who who) {
    this.who = who;
  }

  public Who who() {
    return who;
  }
}
