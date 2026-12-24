package com.filesacross.core.gate;

import static com.filesacross.core.gate.Decision.ALLOWED;
import static com.filesacross.core.gate.Decision.NOT_ALLOWED;
import static com.filesacross.core.gate.Decision.NOT_SIGNED_IN;
import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.gate.Caller.Step;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Every action, tried by every kind of caller. The answers are written by hand. */
class GateTest {

  /** In this order: a visitor, two unfinished sign-ins, the Super Admin, the private command. */
  private static final List<Caller> CALLERS =
      List.of(
          new Caller.Visitor(),
          new Caller.Unfinished(UUID.randomUUID(), Role.SUPER_ADMIN, Step.NEW_APP),
          new Caller.Unfinished(UUID.randomUUID(), Role.SUPER_ADMIN, Step.SAVE_CODES),
          new Caller.Person(UUID.randomUUID(), Role.SUPER_ADMIN),
          new Caller.ServerCommand());

  private static final List<Decision> ANYONE =
      List.of(ALLOWED, ALLOWED, ALLOWED, ALLOWED, NOT_ALLOWED);
  private static final List<Decision> ANY_SESSION =
      List.of(NOT_SIGNED_IN, ALLOWED, ALLOWED, ALLOWED, NOT_ALLOWED);
  private static final List<Decision> SUPER_ADMIN =
      List.of(NOT_SIGNED_IN, NOT_ALLOWED, NOT_ALLOWED, ALLOWED, NOT_ALLOWED);
  private static final List<Decision> COMMAND =
      List.of(NOT_ALLOWED, NOT_ALLOWED, NOT_ALLOWED, NOT_ALLOWED, ALLOWED);

  private static final Map<Action, List<Decision>> EXPECTED =
      Map.ofEntries(
          entry(Action.SEE_SYSTEM_STATUS, ANYONE),
          entry(Action.SET_UP_OWN_ACCOUNT, ANYONE),
          entry(Action.SIGN_IN, ANYONE),
          entry(Action.SEE_WHETHER_REMEMBERED, ANYONE),
          entry(Action.SEE_OWN_SESSION, ANY_SESSION),
          entry(Action.SIGN_OUT, ANY_SESSION),
          entry(
              Action.CONNECT_NEW_APP,
              List.of(NOT_SIGNED_IN, ALLOWED, NOT_ALLOWED, NOT_ALLOWED, NOT_ALLOWED)),
          entry(
              Action.MAKE_FIRST_RECOVERY_CODES,
              List.of(NOT_SIGNED_IN, NOT_ALLOWED, ALLOWED, NOT_ALLOWED, NOT_ALLOWED)),
          entry(
              Action.CONFIRM_RECOVERY_CODES,
              List.of(NOT_SIGNED_IN, NOT_ALLOWED, ALLOWED, ALLOWED, NOT_ALLOWED)),
          entry(Action.MAKE_NEW_RECOVERY_CODES, SUPER_ADMIN),
          entry(Action.FORGET_COMPUTERS, SUPER_ADMIN),
          entry(Action.CREATE_SUPER_ADMIN, COMMAND),
          entry(Action.RESET_SUPER_ADMIN, COMMAND));

  private final Gate gate = new Gate();

  @ParameterizedTest
  @EnumSource(Action.class)
  void decides(Action action) {
    assertThat(CALLERS.stream().map(caller -> gate.decide(caller, action)))
        .containsExactlyElementsOf(EXPECTED.get(action));
  }

  @Test
  void aPersonWithoutAKnownRoleMayDoNothingOfTheSuperAdmin() {
    assertThat(gate.decide(new Caller.Person(UUID.randomUUID(), null), Action.SIGN_OUT))
        .isEqualTo(NOT_ALLOWED);
  }
}
