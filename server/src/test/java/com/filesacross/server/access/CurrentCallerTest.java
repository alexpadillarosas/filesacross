package com.filesacross.server.access;

import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.signin.Sessions;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** An endpoint that asks for a person never goes on without one. */
class CurrentCallerTest {

  private final CurrentCaller caller = new CurrentCaller();

  @Test
  void withoutASessionThereIsNobody() {
    assertThatIllegalStateException().isThrownBy(caller::session);
    assertThatIllegalStateException().isThrownBy(caller::token);
    assertThatIllegalStateException().isThrownBy(caller::id);
    assertThatIllegalStateException().isThrownBy(caller::signedIn);
    assertThatIllegalStateException().isThrownBy(caller::isUnfinished);
    assertThatIllegalStateException().isThrownBy(caller::scope);
  }

  @Test
  void aCallerWithoutAnAccountIsNobody() {
    caller.set(
        new Sessions.Found(
            new Caller.Visitor(), Instant.EPOCH, PracticeScope.NONE, null, null, null, null, null),
        "invented");
    assertThatIllegalStateException().isThrownBy(caller::id);
  }

  @Test
  void withoutAnOpenFormThereIsNoVisitor() {
    var visitor = new CurrentVisitor();
    assertThatIllegalStateException().isThrownBy(visitor::visit);
    assertThatIllegalStateException().isThrownBy(visitor::token);
  }
}
