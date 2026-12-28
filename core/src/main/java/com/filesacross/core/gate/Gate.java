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
    // Whoever works for no practice can only do what belongs to none.
    var condition =
        rule.work()
            .decide(
                switch (caller) {
                  case Caller.Person person -> person.practice();
                  case Caller.Worker worker -> worker.practice();
                  case Caller.GrantHolder holder -> holder.practice();
                  case Caller.Visitor _, Caller.Unfinished _, Caller.ServerCommand _ -> null;
                });
    var mayKnowWhy = !(caller instanceof Caller.GrantHolder holder) || holder.isConfirmed();
    return condition == Decision.ALLOWED || mayKnowWhy ? condition : Decision.NOT_POSSIBLE_NOW;
  }

  private static Decision decideWho(Caller caller, Action.Who who) {
    return switch (who) {
      case ANYONE -> allowedWhen(!isTheServer(caller));
      case SERVER_COMMAND -> allowedWhen(caller instanceof Caller.ServerCommand);
      case ANY_SESSION ->
          withSession(caller, hasARole(caller) || caller instanceof Caller.Unfinished);
      case CONNECTING_APP -> withSession(caller, misses(Step.NEW_APP, caller));
      case SAVING_CODES -> withSession(caller, misses(Step.SAVE_CODES, caller));
      case SAVING_CODES_OR_SIGNED_IN ->
          withSession(caller, hasARole(caller) || misses(Step.SAVE_CODES, caller));
      case SIGNED_IN -> withSession(caller, hasARole(caller));
      case PERSON_OF_PRACTICE -> withSession(caller, hasARole(caller) && !isSuperAdmin(caller));
      case PRACTICE_ADMIN -> withSession(caller, isPracticeAdmin(caller));
      case SUPER_ADMIN -> withSession(caller, isSuperAdmin(caller));
      case SIGNER -> withSession(caller, isSigner(caller));
      case CONFIRMED_SIGNER ->
          withSession(
              caller,
              isSigner(caller)
                  && caller instanceof Caller.GrantHolder holder
                  && holder.isConfirmed());
      case LINK_HOLDER -> withSession(caller, hasLink(caller));
      case CONFIRMED_LINK_HOLDER ->
          withSession(
              caller,
              hasLink(caller)
                  && caller instanceof Caller.GrantHolder holder
                  && holder.isConfirmed());
      case WORKER -> allowedWhen(caller instanceof Caller.Worker);
    };
  }

  private static boolean isTheServer(Caller caller) {
    return caller instanceof Caller.ServerCommand || caller instanceof Caller.Worker;
  }

  private static boolean hasARole(Caller caller) {
    return caller instanceof Caller.Person person && person.role() != null;
  }

  private static boolean isSuperAdmin(Caller caller) {
    return caller instanceof Caller.Person person && person.role() == Role.SUPER_ADMIN;
  }

  private static boolean isPracticeAdmin(Caller caller) {
    return caller instanceof Caller.Person person && person.role() == Role.PRACTICE_ADMIN;
  }

  private static boolean misses(Step step, Caller caller) {
    return caller instanceof Caller.Unfinished unfinished && unfinished.step() == step;
  }

  private static boolean isSigner(Caller caller) {
    return caller instanceof Caller.GrantHolder holder
        && switch (holder.purpose()) {
          case SIGN_ON_TABLET, SIGN_ON_PHONE -> true;
          case UPLOAD -> false;
        };
  }

  private static boolean hasLink(Caller caller) {
    return caller instanceof Caller.GrantHolder holder && holder.purpose() == GrantPurpose.UPLOAD;
  }

  private static Decision withSession(Caller caller, boolean allowed) {
    return caller instanceof Caller.Visitor ? Decision.NOT_SIGNED_IN : allowedWhen(allowed);
  }

  private static Decision allowedWhen(boolean allowed) {
    return allowed ? Decision.ALLOWED : Decision.NOT_ALLOWED;
  }
}
