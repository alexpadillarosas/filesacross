package com.filesacross.core.invitations;

import com.filesacross.core.invitations.Invitations.Person;
import java.time.Instant;
import java.util.List;

/** What came of an invitation, a new one or one that is sent again. */
public sealed interface InvitationResult {

  /** The email waits in the outbox, or was sent already when the same form was sent before. */
  record Sent(Person person) implements InvitationResult {}

  /** No such practice or invitation. */
  record NotFound() implements InvitationResult {}

  enum WrongField {
    NAME_MISSING,
    NAME_TOO_LONG,
    EMAIL_WRONG,
    ROLE_MISSING
  }

  /** Everything that must be corrected. Nobody was invited. */
  record Wrong(List<WrongField> fields) implements InvitationResult {}

  /** For one that is sent again, where nothing else can be wrong. */
  record EmailWrong() implements InvitationResult {}

  /** A person or an open invitation has it, in this practice or in another one. */
  record EmailTaken() implements InvitationResult {}

  /**
   * The practice sent too many within a day. Nothing was sent.
   *
   * @param nextAt when another one can be sent
   */
  record Limit(Instant nextAt) implements InvitationResult {}

  /** This form was sent before with another name or address, or somebody sent another one since. */
  record FormUsed() implements InvitationResult {}

  /** The person has joined, or the invitation was cancelled. */
  record Ended() implements InvitationResult {}
}
