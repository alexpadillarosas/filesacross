package com.filesacross.transfers.filecheck;

/** Why a file isn't accepted. The words go to the server, which has its own list of them. */
enum Why {
  /** It, or something in it, opens only with a password. */
  PASSWORD,
  /** Nobody can say what is in it. */
  NOT_SCANNABLE,
  /** It holds a kind of file that isn't accepted. */
  NOT_ACCEPTED,
  /** It isn't what its name says, or it is two things at once. */
  WRONG_KIND,
  DAMAGED,
  /** More comes out of it than is allowed. */
  TOO_MUCH,
  /** It is about another person than it must be. */
  OTHER_PERSON,
  /** It is about more than one person. */
  SEVERAL_PEOPLE
}
