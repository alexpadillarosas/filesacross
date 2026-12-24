package com.filesacross.core.invitations;

import com.filesacross.core.invitations.Invitations.Person;

/** What came of an invitation, a new one or one that is sent again. */
public sealed interface InvitationResult {

  /** The email waits in the outbox, or was sent already when the same form was sent before. */
  record Sent(Person person) implements InvitationResult {}

  /** No such practice or invitation. */
  record NotFound() implements InvitationResult {}

  record NameMissing() implements InvitationResult {}

  record NameTooLong() implements InvitationResult {}

  record EmailWrong() implements InvitationResult {}

  /** A person or an open invitation has it, in this practice or in another one. */
  record EmailTaken() implements InvitationResult {}

  /** This form was sent before with another name or address, or somebody sent another one since. */
  record FormUsed() implements InvitationResult {}

  /** The person has joined, or the invitation was cancelled. */
  record Ended() implements InvitationResult {}
}
