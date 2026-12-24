package com.filesacross.core.gate;

import static com.filesacross.core.gate.Decision.ALLOWED;
import static com.filesacross.core.gate.Decision.NOT_ALLOWED;
import static com.filesacross.core.gate.Decision.NOT_SIGNED_IN;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Every action, tried by every kind of caller. The answers are written by hand. */
class GateTest {

  private static final List<Decision> ANYONE = List.of(ALLOWED, ALLOWED, NOT_ALLOWED);
  private static final List<Decision> SUPER_ADMIN = List.of(NOT_SIGNED_IN, ALLOWED, NOT_ALLOWED);
  private static final List<Decision> COMMAND = List.of(NOT_ALLOWED, NOT_ALLOWED, ALLOWED);

  /** In this order: a visitor, the Super Admin, the private command. */
  private static final Map<Action, List<Decision>> EXPECTED =
      Map.of(
          Action.SEE_SYSTEM_STATUS, ANYONE,
          Action.SET_UP_OWN_ACCOUNT, ANYONE,
          Action.SIGN_IN, ANYONE,
          Action.SEE_OWN_SESSION, SUPER_ADMIN,
          Action.SIGN_OUT, SUPER_ADMIN,
          Action.CREATE_SUPER_ADMIN, COMMAND,
          Action.RESET_SUPER_ADMIN, COMMAND);

  private final Gate gate = new Gate();

  @ParameterizedTest
  @EnumSource(Action.class)
  void decides(Action action) {
    var callers =
        List.of(
            new Caller.Visitor(),
            new Caller.Person(UUID.randomUUID(), Role.SUPER_ADMIN),
            new Caller.ServerCommand());

    assertThat(callers.stream().map(caller -> gate.decide(caller, action)))
        .containsExactlyElementsOf(EXPECTED.get(action));
  }

  @Test
  void aPersonWithoutAKnownRoleMayDoNothingOfTheSuperAdmin() {
    assertThat(gate.decide(new Caller.Person(UUID.randomUUID(), null), Action.SIGN_OUT))
        .isEqualTo(NOT_ALLOWED);
  }
}
