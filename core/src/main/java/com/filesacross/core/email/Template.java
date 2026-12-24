package com.filesacross.core.email;

import com.filesacross.core.gate.Action;
import java.util.EnumSet;
import java.util.Set;

/**
 * Every kind of email that the product sends, with who reads it and what it may hold (AD-9). The
 * words are in en-AU.properties. A test finds each one by itself.
 */
public enum Template {
  INVITATION(
      Audience.PEOPLE_OF_A_PRACTICE,
      Action.EMAIL_INVITATION,
      EnumSet.of(Field.PERSON_NAME, Field.PRACTICE_NAME, Field.DAYS, Field.LINK));

  private final Audience audience;
  private final Action action;
  private final Set<Field> fields;

  Template(Audience audience, Action action, Set<Field> fields) {
    if (!fields.stream().allMatch(field -> field.isFor(audience))) {
      throw new IllegalArgumentException("These readers may not see every field");
    }
    this.audience = audience;
    this.action = action;
    this.fields = Set.copyOf(fields);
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
}
