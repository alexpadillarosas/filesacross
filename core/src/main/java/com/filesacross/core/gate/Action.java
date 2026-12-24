package com.filesacross.core.gate;

/** Everything that can be done, who may do it, and what kind of work it is for a practice. */
public enum Action implements Gate.Rule {
  SEE_SYSTEM_STATUS(Who.ANYONE),
  /** With the link of the private command, which is checked too. */
  SET_UP_OWN_ACCOUNT(Who.ANYONE),
  SIGN_IN(Who.ANYONE),
  /** Whether this browser holds a token that makes the code needless. */
  SEE_WHETHER_REMEMBERED(Who.ANYONE),
  SEE_OWN_SESSION(Who.ANY_SESSION),
  SIGN_OUT(Who.ANY_SESSION),
  CONNECT_NEW_APP(Who.CONNECTING_APP),
  MAKE_FIRST_RECOVERY_CODES(Who.SAVING_CODES),
  MAKE_NEW_RECOVERY_CODES(Who.SUPER_ADMIN),
  CONFIRM_RECOVERY_CODES(Who.SAVING_CODES_OR_SUPER_ADMIN),
  FORGET_COMPUTERS(Who.SUPER_ADMIN),
  LIST_PRACTICES(Who.SUPER_ADMIN),
  CREATE_PRACTICE(Who.SUPER_ADMIN),
  CREATE_SUPER_ADMIN(Who.SERVER_COMMAND),
  RESET_SUPER_ADMIN(Who.SERVER_COMMAND);

  public enum Who {
    /** Visitors and signed-in people. */
    ANYONE,
    /** Everybody with a session, also while a step of the sign-in is missing. */
    ANY_SESSION,
    /** Only who used a recovery code and has no authenticator app yet. */
    CONNECTING_APP,
    /** Only who must still save recovery codes to finish the sign-in. */
    SAVING_CODES,
    SAVING_CODES_OR_SUPER_ADMIN,
    /** Signed in completely. */
    SUPER_ADMIN,
    SERVER_COMMAND
  }

  private final Who who;
  private final Work work;

  /** For everything so far: about a person's own account, or work of the platform. */
  Action(Who who) {
    this.who = who;
    this.work = Work.NOT_OF_A_PRACTICE;
  }

  @Override
  public Who who() {
    return who;
  }

  @Override
  public Work work() {
    return work;
  }
}
