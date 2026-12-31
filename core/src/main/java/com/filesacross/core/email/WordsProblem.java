package com.filesacross.core.email;

/** Why nobody can use these words for an email (AD-9). */
public enum WordsProblem {
  EMPTY,
  TOO_LONG,
  /** The subject is one line. */
  LINE_BREAK,
  /** HTML begins with it. */
  ANGLE_BRACKET,
  UNSEEN_CHARACTER,
  /** Something in braces that isn't one of the fields of this email. */
  UNKNOWN_FIELD,
  /** A field of other emails, which these readers may never see. */
  FIELD_NOT_FOR_READERS,
  LONE_BRACE,
  FIELD_TOO_OFTEN,
  FIELD_MISSING,
  /** The link or the code belongs in the text, and there only once. So does how it stands. */
  SECRET_NOT_ONCE,
  /** Otherwise the characters beside it would become a part of it. */
  LINK_NOT_ALONE,
  /** Somebody chose this name, so with the characters beside it, it could become something else. */
  NAME_NOT_FREE,
  /** Or anything that a mail program makes a link of. Every link is a field. */
  WEB_ADDRESS,
  /** A mail program could show other words for it. */
  ENCODED_WORD,
  /** Two stars make a whole line bold, and only in some emails. */
  STARS,
  /** What comes after them could be overlooked. */
  TOO_MANY_EMPTY_LINES,
  /** One of those that must stay as they are. */
  SENTENCE_MISSING
}
