package com.filesacross.server.access;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.signin.Sessions;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.RequestScoped;
import java.util.UUID;

/** Who makes this request, as the gate saw it. */
@RequestScoped
public class CurrentCaller {

  private Sessions.Found session;
  private String token;

  void set(Sessions.Found session, String token) {
    this.session = session;
    this.token = token;
  }

  /** For an endpoint that needs a session. */
  public Sessions.Found session() {
    if (session == null) {
      throw new IllegalStateException("This endpoint is open to visitors");
    }
    return session;
  }

  /** Of the session. */
  public String token() {
    session();
    return token;
  }

  /** For a change that asks again, when its turn comes, whether this session is still there. */
  public SignedIn signedIn() {
    return SignedIn.with(id(), token());
  }

  /** The practice of the session, for every transaction of this request. */
  public PracticeScope scope() {
    return session().scope();
  }

  /** Whether this is the practice of the session. Any other one is "not found" (Q-5). */
  public boolean belongsTo(UUID practice) {
    return session().caller() instanceof Caller.Person person
        && person.practice() != null
        && person.practice().id().equals(practice);
  }

  public UUID id() {
    return switch (session().caller()) {
      case Caller.Person person -> person.id();
      case Caller.Unfinished unfinished -> unfinished.id();
      case Caller.Visitor _, Caller.GrantHolder _, Caller.ServerCommand _, Caller.Worker _ ->
          throw new IllegalStateException("This caller has no session");
    };
  }

  /** Whether a step of the sign-in is still missing. */
  public boolean isUnfinished() {
    return session().caller() instanceof Caller.Unfinished;
  }
}
