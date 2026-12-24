package com.filesacross.core.gate;

import com.filesacross.core.gate.Caller.Step;
import jakarta.enterprise.context.ApplicationScoped;

/** The one place that decides whether somebody may do something (AD-4). */
@ApplicationScoped
public class Gate {

  /** What the gate reads of an {@link Action}. */
  interface Rule {
    Action.Who who();

    Work work();
  }

  /** Who somebody is comes first, then the condition of the practice. */
  public Decision decide(Caller caller, Action action) {
    return decide(caller, (Rule) action);
  }

  /** Tests give rules that no action has yet. */
  Decision decide(Caller caller, Rule rule) {
    var decision = decideWho(caller, rule.who());
    if (decision != Decision.ALLOWED) {
      return decision;
    }
    // Whoever isn't a person of a practice can only do what belongs to none.
    return rule.work().decide(caller instanceof Caller.Person person ? person.practice() : null);
  }

  private static Decision decideWho(Caller caller, Action.Who who) {
    return switch (who) {
      case ANYONE -> allowedWhen(!(caller instanceof Caller.ServerCommand));
      case SERVER_COMMAND -> allowedWhen(caller instanceof Caller.ServerCommand);
      case ANY_SESSION ->
          withSession(caller, hasARole(caller) || caller instanceof Caller.Unfinished);
      case CONNECTING_APP -> withSession(caller, misses(Step.NEW_APP, caller));
      case SAVING_CODES -> withSession(caller, misses(Step.SAVE_CODES, caller));
      case SAVING_CODES_OR_SUPER_ADMIN ->
          withSession(caller, isSuperAdmin(caller) || misses(Step.SAVE_CODES, caller));
      case SUPER_ADMIN -> withSession(caller, isSuperAdmin(caller));
    };
  }

  private static boolean hasARole(Caller caller) {
    return caller instanceof Caller.Person person && person.role() != null;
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
