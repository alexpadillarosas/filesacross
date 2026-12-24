package com.filesacross.core.email;

import com.filesacross.core.gate.Action;
import java.util.EnumSet;
import java.util.Set;

/**
 * Every kind of email that the product sends, with who reads it and what it may hold (AD-9). The
 * words are in en-AU.properties. A test finds each one by itself.
 */
public enum Template {
  /** To an address that nobody has confirmed, so it doesn't hold the name that somebody typed. */
  INVITATION(
      Audience.PEOPLE_OF_A_PRACTICE,
      Action.EMAIL_INVITATION,
      EnumSet.of(Field.ROLE, Field.PRACTICE_NAME, Field.DAYS, Field.LINK)),
  /**
   * To an address that nobody has confirmed, so it may be wrong. It holds nothing that somebody
   * typed, not even the name of the practice, which nobody has checked (AD-9).
   */
  REPLY_INBOX_CODE(
      Audience.PEOPLE_OF_A_PRACTICE,
      Action.EMAIL_REPLY_INBOX_CODE,
      EnumSet.of(Field.MINUTES, Field.CODE)),
  /** A checked practice has other details now, so it can't send until it is checked again. */
  PRACTICE_CHANGED(
      Audience.SUPER_ADMIN, Action.EMAIL_PRACTICE_CHANGED, EnumSet.of(Field.PRACTICE_NAME));

  private final Audience audience;
  private final Action action;
  private final Set<Field> fields;
  private final Field secret;

  Template(Audience audience, Action action, Set<Field> fields) {
    if (!fields.stream().allMatch(field -> field.isFor(audience))) {
      throw new IllegalArgumentException("These readers may not see every field");
    }
    this.audience = audience;
    this.action = action;
    this.fields = Set.copyOf(fields);
    var secrets = fields.stream().filter(Field::isSecret).toList();
    if (secrets.size() > 1) {
      throw new IllegalArgumentException("An email holds one link or one code at most");
    }
    this.secret = secrets.isEmpty() ? null : secrets.getFirst();
  }

  public Audience audience() {
    return audience;
  }

  /** What the gate is asked before each one is sent. */
  public Action action() {
    return action;
  }

  public Set<Field> fields() {
    return fields;
  }

  /** The one that is encrypted while the email waits, or null when it holds none. */
  Field secret() {
    return secret;
  }
}
