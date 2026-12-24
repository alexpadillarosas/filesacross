package com.filesacross.core.gate;

import com.filesacross.core.gate.Caller.Step;
import jakarta.enterprise.context.ApplicationScoped;

/** The one place that decides whether somebody may do something (AD-4). */
@ApplicationScoped
public class Gate {

  public Decision decide(Caller caller, Action action) {
    return switch (action.who()) {
      case ANYONE -> allowedWhen(!(caller instanceof Caller.ServerCommand));
      case SERVER_COMMAND -> allowedWhen(caller instanceof Caller.ServerCommand);
      case ANY_SESSION ->
          withSession(caller, isSuperAdmin(caller) || caller instanceof Caller.Unfinished);
      case CONNECTING_APP -> withSession(caller, misses(Step.NEW_APP, caller));
      case SAVING_CODES -> withSession(caller, misses(Step.SAVE_CODES, caller));
      case SAVING_CODES_OR_SUPER_ADMIN ->
          withSession(caller, isSuperAdmin(caller) || misses(Step.SAVE_CODES, caller));
      case SUPER_ADMIN -> withSession(caller, isSuperAdmin(caller));
    };
  }

  private static boolean isSuperAdmin(Caller caller) {
    return caller instanceof Caller.Person person && person.role() == Role.SUPER_ADMIN;
  }

  private static boolean misses(Step step, Caller caller) {
    return caller instanceof Caller.Unfinished unfinished && unfinished.step() == step;
  }

  private static Decision withSession(Caller caller, boolean allowed) {
    return caller instanceof Caller.Visitor ? Decision.NOT_SIGNED_IN : allowedWhen(allowed);
  }

  private static Decision allowedWhen(boolean allowed) {
    return allowed ? Decision.ALLOWED : Decision.NOT_ALLOWED;
  }
}
