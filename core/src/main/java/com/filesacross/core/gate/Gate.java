package com.filesacross.core.gate;

import jakarta.enterprise.context.ApplicationScoped;

/** The one place that decides whether somebody may do something (AD-4). */
@ApplicationScoped
public class Gate {

  public Decision decide(Caller caller, Action action) {
    return switch (action.who()) {
      case ANYONE -> allowedWhen(!(caller instanceof Caller.ServerCommand));
      case SERVER_COMMAND -> allowedWhen(caller instanceof Caller.ServerCommand);
      case SUPER_ADMIN ->
          switch (caller) {
            case Caller.Visitor _ -> Decision.NOT_SIGNED_IN;
            case Caller.Person person -> allowedWhen(person.role() == Role.SUPER_ADMIN);
            case Caller.ServerCommand _ -> Decision.NOT_ALLOWED;
          };
    };
  }

  private static Decision allowedWhen(boolean allowed) {
    return allowed ? Decision.ALLOWED : Decision.NOT_ALLOWED;
  }
}
