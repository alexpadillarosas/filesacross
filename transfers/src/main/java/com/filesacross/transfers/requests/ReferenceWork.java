package com.filesacross.transfers.requests;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.access.AccessCodes;
import com.filesacross.core.access.AccessCodes.NewCode;
import com.filesacross.core.access.AccessCodes.Purpose;
import com.filesacross.core.access.ReferenceTries;
import com.filesacross.core.access.ReferenceTries.Kind;
import com.filesacross.core.access.ReferenceTries.Waiting;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.log.ErrorSummary;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jboss.logging.Logger;

/**
 * What {@link TypedReferences} leaves for later, because it would take longer for a real Reference:
 * sending the code that somebody pressed for, and locking a link after too many wrong codes. Only
 * here a press is looked up, and nobody hears what came of it.
 */
@ApplicationScoped
public class ReferenceWork {

  private static final Logger LOG = Logger.getLogger(ReferenceWork.class);

  /** For the log. */
  private static final String WHAT = "Looking at a typed Reference";

  /** Afterwards nobody waits for that code any more. */
  private static final Duration LONGEST_WAIT = Duration.ofMinutes(10);

  /** For each kind, so that newer presses never wait long for codes that are judged. */
  private static final Duration LONGEST_RUN = Duration.ofMinutes(1);

  private final Transactions transactions;
  private final ReferenceTries tries;
  private final AccessCodes codes;
  private final RequestLinks requests;
  private final Clock clock;
  private volatile boolean stopping;

  public ReferenceWork(
      Transactions transactions,
      ReferenceTries tries,
      AccessCodes codes,
      RequestLinks requests,
      Clock clock) {
    this.transactions = transactions;
    this.tries = tries;
    this.codes = codes;
    this.requests = requests;
    this.clock = clock;
  }

  /** The one under way is finished, and no other one begins. */
  public void stop() {
    stopping = true;
  }

  /** What isn't done stays, and is tried again in the next run. */
  public void runDue() {
    run(
        PracticeScope.NONE,
        connection -> {
          tries.finishOld(connection, LONGEST_WAIT);
          return null;
        });
    // References that this run leaves alone from now on.
    var except = new HashSet<String>();
    // Somebody waits for these.
    each(Kind.ASK, except, (one, found, _) -> send(one, found));
    each(
        Kind.CODE,
        except,
        (one, found, until) -> {
          judge(one.reference(), found, until);
          // That was for all with this Reference.
          except.add(one.reference());
          return true;
        });
  }

  private interface Work {
    /** False when nothing else of this kind can be done now. */
    boolean on(Waiting one, References.Found found, Instant until);
  }

  /** Each by itself, so that none waits for another one's failure. */
  private void each(Kind kind, Set<String> except, Work work) {
    var end = clock.instant().plus(LONGEST_RUN);
    List<Waiting> all;
    do {
      if (stopping) {
        return;
      }
      var until = clock.instant();
      all =
          run(
              PracticeScope.NONE,
              connection -> ReferenceTries.waiting(connection, kind, until, except));
      var found = find(kind, all, until);
      for (var one : all) {
        if (stopping || !clock.instant().isBefore(end)) {
          return;
        }
        var request = found.get(one.reference());
        if (request == null || except.contains(one.reference())) {
          continue;
        }
        try {
          if (!work.on(one, request, until)) {
            return;
          }
        } catch (RuntimeException e) {
          // Somebody holds that Request, and each of these would wait for it as long.
          except.add(one.reference());
          LOG.errorf("%s failed: %s", WHAT, ErrorSummary.of(e));
        }
      }
      // There can be more. Those that failed don't keep them away.
    } while (all.size() == ReferenceTries.MOST_WAITING);
  }

  /** The Requests that there are. With any other Reference, there is nothing to do. */
  private Map<String, References.Found> find(Kind kind, List<Waiting> all, Instant until) {
    return run(
        PracticeScope.NONE,
        connection -> {
          var found = new HashMap<String, References.Found>();
          var invented = new HashSet<String>();
          for (var one : all) {
            var reference = one.reference();
            if (!found.containsKey(reference) && !invented.contains(reference)) {
              References.find(connection, reference)
                  .ifPresentOrElse(
                      request -> found.put(reference, request), () -> invented.add(reference));
            }
          }
          tries.finish(connection, kind, invented, until);
          return found;
        });
  }

  /** Once for all codes with this Reference. */
  private void judge(String reference, References.Found found, Instant until) {
    run(
        found.scope(),
        connection -> {
          if (requests.judgeByReference(connection, found.request())) {
            tries.finish(connection, Kind.CODE, List.of(reference), until);
          } else {
            tries.putOff(connection, Kind.CODE, reference, until);
          }
          return null;
        });
  }

  private boolean send(Waiting one, References.Found found) {
    // Without a code first, so that a press that sends nothing calls no other service.
    if (!send(one, found, null)) {
      return true;
    }
    NewCode code;
    try {
      code = codes.prepare(Purpose.OPEN_LINK);
    } catch (TemporarilyUnavailableException e) {
      // The next one would only wait as long.
      LOG.errorf("No code could be made: %s", ErrorSummary.of(e));
      return false;
    }
    send(one, found, code);
    return true;
  }

  /** Whether it needs a code. */
  private boolean send(Waiting one, References.Found found, NewCode code) {
    return run(
        found.scope(),
        connection ->
            requests.sendByReference(
                connection, found.request(), code, c -> tries.finish(c, one.id())));
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, WHAT, work);
  }
}
