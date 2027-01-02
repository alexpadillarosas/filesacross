package com.filesacross.core.email;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/**
 * What only a module knows about the emails that it adds to the {@link Outbox}, and {@link
 * EmailWorker} must ask or tell (AD-1).
 */
public interface ModuleEmails {

  /** Whether an email that waits can still leave. */
  enum Validity {
    YES,
    /** Not now. It is asked again some time later, and no try is used up. */
    WAIT,
    /** Never again, so it is removed. */
    NO
  }

  /**
   * An email of this module.
   *
   * @param id its own
   * @param template its kind
   * @param subject what it is about
   * @param grant that its link or its code belongs to, or null when it has neither
   * @param code that it brings, or null
   */
  record Sent(UUID id, Template template, UUID subject, UUID grant, UUID code) {}

  /** Whether the module adds emails of this kind. At most one module does. */
  boolean isFor(Template template);

  /** The standard words of its kinds. Core has them, unless they belong to a trade. */
  default Letter.Words words() {
    return Letter.OURS;
  }

  /**
   * What a field says whose words are those of a module, as an example, or nothing when no kind of
   * this module has it. For one that can be empty, what it says when it isn't.
   */
  default String wordsOf(Field field) {
    return "";
  }

  /**
   * Asked in the transaction that takes the email to send it, after the gate.
   *
   * @param recipient the address that it would go to
   */
  Validity validity(Connection connection, Sent email, String recipient) throws SQLException;

  /**
   * What it must say by now, or nothing when its words are still right. Only for one that can wait
   * until they aren't. Asked after {@link #validity}, in the same transaction. It has no link and
   * no code.
   */
  default Optional<Letter> wordsNow(Connection connection, Sent email) throws SQLException {
    return Optional.empty();
  }

  /**
   * It has never left, and nothing tries it again. In the transaction that ends it, while its row
   * is still there. Not when the module removed it itself.
   */
  void neverLeft(Connection connection, Sent email) throws SQLException;

  /**
   * The provider reported something new about it. In the transaction that keeps the report, and
   * only for a report that says more than the one before.
   *
   * @param before what was reported last, or null
   */
  void reported(Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind)
      throws SQLException;
}
