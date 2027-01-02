package com.filesacross.transfers.directory;

/** Where a Request to an Old Practice may go, or why it may go nowhere. */
public sealed interface SendingAddress {

  /** Somebody called the Old Practice, and it gave this address. The only one to send to. */
  record Confirmed(String email) implements SendingAddress {}

  /** Nothing may be sent. */
  enum None implements SendingAddress {
    /** Nobody has called yet. Also when the call of another practice waits, which nobody says. */
    NOT_CONFIRMED,
    /** The own practice called, and a second person must still find the number on the web page. */
    WAITS_FOR_SECOND_PERSON,
    /** The entry can be there twice, and the Super Admin hasn't decided about it yet. */
    POSSIBLE_DUPLICATE,
    /**
     * It was confirmed, but an email to it came back. No practice may learn whose email that was,
     * as with the next one.
     */
    RETURNED,
    /** It was confirmed, but somebody there marked an email as spam. */
    COMPLAINT,
    /**
     * It has one, but somebody wants to replace it, and nobody has decided yet. Everything to it is
     * on hold. No practice may learn whose proposal that is, unless it is its own.
     */
    CHANGE_PROPOSED,
    /**
     * The Super Admin found that another entry is the same Old Practice, and that one stays. Its
     * address is the one to use, once a job has moved the Request there.
     */
    MERGED,
    /** The Super Admin found that nobody may use this entry. */
    REJECTED
  }
}
