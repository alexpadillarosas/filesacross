package com.filesacross.transfers.requests;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.access.AccessCodes;
import com.filesacross.core.access.AccessCodes.Hashed;
import com.filesacross.core.access.AccessCodes.NewCode;
import com.filesacross.core.access.AccessCodes.Purpose;
import com.filesacross.core.access.Grants.TimeLeft;
import com.filesacross.core.access.LinkTries;
import com.filesacross.core.access.LinkTries.Counted;
import com.filesacross.core.access.LinkVisitor;
import com.filesacross.core.access.LinkVisits;
import com.filesacross.core.access.LinkVisits.Started;
import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.access.UploadLinks.Link;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.Field;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.GrantPurpose;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.RunningTries;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.transfers.directory.Addresses;
import com.filesacross.transfers.requests.LinkAnswer.Issued;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * An Old Practice opens a Request with the link from its email (AD-12). The link itself shows only
 * who asks. A code, which goes only to the address that the link went to, opens a visit of this one
 * Request in this one browser.
 *
 * <p>Nothing is believed from before: every use asks {@link LinkConditions} again. A code is
 * counted as a wrong try in one transaction, compared after that is saved, and only then opens
 * something in another one. Whoever holds more than one thing takes the practice first, then the
 * entry of the Directory, the pack, the Request, the link, and its visits.
 */
@ApplicationScoped
public class RequestLinks {

  /** For the log. */
  private static final String WHAT = "Opening a Request with its link";

  /** For each link. The database counts, and this only keeps its connections for others. */
  private static final int TRIES_AT_ONCE = 3;

  private final RunningTries<UUID> sending = new RunningTries<>(1);
  private final RunningTries<UUID> entering = new RunningTries<>(TRIES_AT_ONCE);

  private final Transactions transactions;
  private final UploadLinks links;
  private final LinkVisits visits;
  private final LinkTries tries;
  private final AccessCodes codes;
  private final RequestLifecycle lifecycle;
  private final History history;
  private final Gate gate;
  private final Clock clock;

  public RequestLinks(
      Transactions transactions,
      UploadLinks links,
      LinkVisits visits,
      LinkTries tries,
      AccessCodes codes,
      RequestLifecycle lifecycle,
      History history,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.links = links;
    this.visits = visits;
    this.tries = tries;
    this.codes = codes;
    this.lifecycle = lifecycle;
    this.history = history;
    this.gate = gate;
    this.clock = clock;
  }

  /**
   * What a browser holds. The server made each token for one link, after the right code. Whatever
   * else a browser brings is worth nothing.
   */
  public interface Browser {

    /** Its token for a visit of this link, or null. */
    String visit(UUID link);

    /** Its token when it is remembered for this link, or null. */
    String remembered(UUID link);
  }

  /**
   * The page of a link. It sends nothing: email security software opens links by itself.
   *
   * @param reopens whether a browser that is remembered has the Request open then. Not when the
   *     page asks by itself, or closing it in one window would open it again in another
   */
  public LinkAnswer open(String token, boolean reopens, Browser browser) {
    var scope = UploadLinks.scopeOf(transactions, token);
    return scope.isEmpty()
        ? new LinkAnswer.Unknown()
        : run(
            scope.get(),
            connection -> {
              holdForVisit(connection, links.find(connection, token), reopens, browser);
              var link = links.hold(connection, token);
              return link.isEmpty()
                  ? new LinkAnswer.Unknown()
                  : show(connection, link.get(), reopens, browser);
            });
  }

  /**
   * The same for a page that was loaded again, and doesn't have the link any more. Only a browser
   * that has it open or is remembered hears anything.
   */
  public LinkAnswer resume(UUID grant, boolean reopens, Browser browser) {
    var scope = UploadLinks.scopeOf(transactions, grant);
    return scope.isEmpty()
        ? new LinkAnswer.Unknown()
        : run(
            scope.get(),
            connection -> {
              holdForVisit(connection, links.find(connection, grant), reopens, browser);
              var link = links.hold(connection, grant);
              return link.isEmpty()
                      || !visits.isKnown(
                          connection, grant, browser.visit(grant), browser.remembered(grant))
                  ? new LinkAnswer.Unknown()
                  : show(connection, link.get(), reopens, browser);
            });
  }

  /** A visit can begin without a code, so nobody may suspend the practice at the same moment. */
  private void holdForVisit(
      Connection connection, Optional<Link> link, boolean reopens, Browser browser)
      throws SQLException {
    if (reopens
        && link.isPresent()
        && visits.isKnown(connection, link.get().id(), null, browser.remembered(link.get().id()))) {
      PracticeLock.hold(connection);
    }
  }

  private LinkAnswer show(Connection connection, Link link, boolean reopens, Browser browser)
      throws SQLException {
    var conditions = conditions(connection, link);
    if (!conditions.works()) {
      return shown(connection, link, conditions, null, Issued.NOTHING);
    }
    var basis = conditions.basis();
    var end = visits.endOf(connection, link.id(), browser.visit(link.id()), basis);
    if (end.isPresent()) {
      return shown(connection, link, conditions, end.get(), Issued.NOTHING);
    }
    var started =
        reopens && visits.isRemembered(connection, link.id(), browser.remembered(link.id()), basis)
            ? visits.startRemembered(connection, link, basis)
            : Optional.<Started>empty();
    return started.isEmpty()
        ? shown(connection, link, conditions, null, Issued.NOTHING)
        : shown(
            connection,
            link,
            conditions,
            started.get().end(),
            new Issued(started.get().token(), null, null));
  }

  /**
   * Whether it works now. When it has ended or nobody may use it, whatever is open with it ends for
   * good, so nothing comes back when that changes. After a release, a visit opens nothing either,
   * but its page can still ask what came of it.
   */
  private LinkConditions conditions(Connection connection, Link link) throws SQLException {
    var conditions = LinkConditions.of(connection, gate, link, clock.instant());
    if (conditions.practice() == null
        || conditions.state().isOver() && !ReleaseNews.isReleased(connection, links, link)) {
      LinkVisits.endAll(connection, link);
    }
    return conditions;
  }

  /**
   * @param end of the visit in this browser, or null
   */
  private LinkAnswer.Shown shown(
      Connection connection, Link link, LinkConditions conditions, Instant end, Issued issued)
      throws SQLException {
    return shown(connection, link, conditions, false, end, issued);
  }

  private LinkAnswer.Shown shown(
      Connection connection,
      Link link,
      LinkConditions conditions,
      boolean isSent,
      Instant end,
      Issued issued)
      throws SQLException {
    var practice = conditions.practice();
    return new LinkAnswer.Shown(
        link.id(),
        conditions.state(),
        practice == null ? null : practice.name(),
        practice == null ? null : practice.phone(),
        link.codesSent(),
        conditions.works() && !codes.open(connection, link.id()).isEmpty(),
        Math.toIntExact(SettingValues.time(connection, Setting.REMEMBERED_BROWSER).toDays()),
        isSent,
        end == null ? null : visits.timeLeft(connection, end),
        issued,
        end != null && conditions.works() && link.isForAdding());
  }

  /** What to do with a link that is held. */
  private interface WithLink {
    LinkAnswer run(Connection connection, Link link) throws SQLException;
  }

  /**
   * For whoever has the link itself.
   *
   * @param grant that the page names, which must be the one of this token
   */
  private LinkAnswer withToken(PracticeScope scope, UUID grant, String token, WithLink work) {
    return run(
        scope,
        connection -> {
          var link = links.hold(connection, token);
          return link.isEmpty() || !link.get().id().equals(grant)
              ? new LinkAnswer.Unknown()
              : work.run(connection, link.get());
        });
  }

  /**
   * A code by email. Earlier ones go on working, because emails can arrive in any order.
   *
   * @param codesSent as the page showed it. When another one was sent since, by a press whose
   *     answer was lost or in another window, nothing more is sent as long as one works
   */
  public LinkAnswer sendCode(UUID grant, String token, int codesSent, Browser browser) {
    var scope = UploadLinks.scopeOf(transactions, token);
    if (scope.isEmpty()) {
      return new LinkAnswer.Unknown();
    }
    // Without a code first, so that a press that sends nothing calls no other service.
    var answer =
        withToken(
            scope.get(),
            grant,
            token,
            (connection, link) -> sendCode(connection, link, codesSent, browser, null));
    return answer != null
        ? answer
        : sending.run(
            grant,
            () -> {
              var code = codes.prepare(Purpose.OPEN_LINK);
              return withToken(
                  scope.get(),
                  grant,
                  token,
                  (connection, link) -> sendCode(connection, link, codesSent, browser, code));
            });
  }

  /**
   * @param code null when none is prepared yet
   * @return null when it needs one. Nothing has changed then
   */
  private LinkAnswer sendCode(
      Connection connection, Link link, int codesSent, Browser browser, NewCode code)
      throws SQLException {
    var conditions = conditions(connection, link);
    if (!conditions.works()) {
      return new LinkAnswer.Changed();
    }
    if (link.codesSent() != codesSent && !codes.open(connection, link.id()).isEmpty()) {
      return show(connection, link, false, browser);
    }
    var wait = codes.waitUntil(connection, Purpose.OPEN_LINK, link.subject(), link.unlockedAt());
    if (wait.isPresent()) {
      return new LinkAnswer.CodeLimit(wait.get());
    }
    if (code == null) {
      return null;
    }
    UploadLinks.countCode(connection, link);
    codes.send(
        connection,
        Purpose.OPEN_LINK,
        link.id(),
        conditions.address(),
        Map.of(Field.REFERENCE, RequestRows.referenceOf(connection, link.subject())),
        code);
    var now = links.hold(connection, link.id()).orElseThrow();
    var end = visits.endOf(connection, link.id(), browser.visit(link.id()), conditions.basis());
    return shown(connection, now, conditions, true, end.orElse(null), Issued.NOTHING);
  }

  /**
   * Either the end of a try, or what its code must be compared with.
   *
   * @param usedUp those that worked before. Typing one is no wrong try, because an answer can have
   *     been lost after it was used
   */
  private record Begun(
      LinkAnswer end, Counted.Yes counted, List<Hashed> codes, List<Hashed> usedUp) {

    private static Begun ended(LinkAnswer end) {
      return new Begun(end, null, null, null);
    }
  }

  /**
   * The code from the email. The browser gets new secrets then, so what it held before opens
   * nothing, whoever put it there. When that answer is lost, it needs another code. A browser that
   * has the Request open already keeps what it has, and nothing changes.
   *
   * @param isRemembered whether this browser shall need no code next time
   */
  public LinkAnswer enter(
      UUID grant,
      String token,
      String typed,
      boolean isRemembered,
      Browser browser,
      LinkVisitor visitor) {
    var scope = UploadLinks.scopeOf(transactions, token);
    if (scope.isEmpty()) {
      return new LinkAnswer.Unknown();
    }
    var digits = AccessCodes.digitsIn(typed);
    return entering.run(
        grant,
        () -> {
          var begun = new Begun[1];
          var end =
              withToken(
                  scope.get(),
                  grant,
                  token,
                  (connection, link) -> {
                    begun[0] = begin(connection, link, digits.isPresent(), browser, visitor);
                    return begun[0].end();
                  });
          if (end != null) {
            return end;
          }
          var counted = begun[0].counted();
          var right = codes.rightOne(begun[0].codes(), digits.orElseThrow());
          return right.isPresent()
              ? openWith(
                  scope.get(),
                  grant,
                  right.get(),
                  isRemembered,
                  browser,
                  counted.compareBy(),
                  (connection, answer) -> {
                    if (!(answer instanceof LinkAnswer.Unknown)) {
                      LinkTries.takeBack(connection, counted.id());
                    }
                  })
              : withToken(
                  scope.get(),
                  grant,
                  token,
                  (connection, link) ->
                      refuse(
                          connection,
                          link,
                          counted,
                          begun[0].codes().isEmpty(),
                          codes.rightOne(begun[0].usedUp(), digits.orElseThrow()).isPresent()));
        });
  }

  private Begun begin(
      Connection connection, Link link, boolean isACode, Browser browser, LinkVisitor visitor)
      throws SQLException {
    var conditions = conditions(connection, link);
    if (!conditions.works()) {
      return Begun.ended(new LinkAnswer.Changed());
    }
    var end = visits.endOf(connection, link.id(), browser.visit(link.id()), conditions.basis());
    if (end.isPresent()) {
      return Begun.ended(shown(connection, link, conditions, end.get(), Issued.NOTHING));
    }
    if (!isACode) {
      return Begun.ended(new LinkAnswer.NotACode());
    }
    return switch (tries.count(connection, link, byReference(connection, link, false), visitor)) {
      case Counted.Yes counted ->
          new Begun(
              null,
              counted,
              codes.open(connection, link.id()),
              codes.usedUp(connection, link.id()));
      case Counted.Blocked(var until) -> Begun.ended(new LinkAnswer.Blocked(until));
      case Counted.TooMany() -> {
        // Something failed after the last one, before it could lock the link. Or codes with the
        // Reference are still being compared, and then ReferenceWork judges them.
        visits.afterWrong(connection, link, Integer.MAX_VALUE, byReference(connection, link, true));
        yield Begun.ended(new LinkAnswer.Changed());
      }
    };
  }

  private LinkAnswer refuse(
      Connection connection, Link link, Counted.Yes counted, boolean isTooOld, boolean isUsedUp)
      throws SQLException {
    if (isUsedUp) {
      LinkTries.takeBack(connection, counted.id());
      return conditions(connection, link).works()
          ? new LinkAnswer.CodeTooOld()
          : new LinkAnswer.Changed();
    }
    if (visits.afterWrong(connection, link, counted.number(), byReference(connection, link, true))
        || !conditions(connection, link).works()) {
      return new LinkAnswer.Changed();
    }
    if (counted.left() == 0) {
      return new LinkAnswer.Blocked(counted.until());
    }
    return isTooOld ? new LinkAnswer.CodeTooOld() : new LinkAnswer.WrongCode(counted.left());
  }

  /** What becomes of the tries, in the transaction that opens the link or doesn't. */
  interface Afterwards {
    void run(Connection connection, LinkAnswer answer) throws SQLException;
  }

  /**
   * After the right code, however the visitor came to it.
   *
   * @param grant that the code belongs to
   * @param compareBy from then on it counts as a wrong one, so it opens nothing
   */
  LinkAnswer openWith(
      PracticeScope scope,
      UUID grant,
      Hashed code,
      boolean isRemembered,
      Browser browser,
      Instant compareBy,
      Afterwards afterwards) {
    return run(
        scope,
        connection -> {
          var answer = openWith(connection, grant, code, isRemembered, browser, compareBy);
          afterwards.run(connection, answer);
          return answer;
        });
  }

  private LinkAnswer openWith(
      Connection connection,
      UUID grant,
      Hashed code,
      boolean isRemembered,
      Browser browser,
      Instant compareBy)
      throws SQLException {
    PracticeLock.hold(connection);
    var request = links.find(connection, grant).map(Link::subject);
    if (request.isPresent()) {
      var entry = RequestRows.entryOf(connection, request.get());
      var pack = RequestRows.packOf(connection, request.get());
      if (entry.isPresent() && pack.isPresent()) {
        Addresses.hold(connection, entry.get());
        // Whoever changes a Request holds its pack, so its status stays as it is found here.
        PackRows.hold(connection, pack.get());
      }
    }
    var found = links.hold(connection, grant);
    if (found.isEmpty()) {
      return new LinkAnswer.Unknown();
    }
    // Whoever locks the link holds it too, so nobody has counted this one as a wrong one yet.
    if (!clock.instant().isBefore(compareBy)) {
      throw new TemporarilyUnavailableException("Opening the link took too long");
    }
    var link = found.get();
    var conditions = conditions(connection, link);
    if (!conditions.works()) {
      return new LinkAnswer.Changed();
    }
    if (!codes.use(connection, code)) {
      // Somebody else used it since it was compared, or this browser did when pressed twice.
      return new LinkAnswer.CodeTooOld();
    }
    if (isSent(connection, link.subject())) {
      lifecycle.change(connection, Actor.VISITOR, link.subject(), Status.OPENED, null);
    }
    history.record(connection, HistoryEvent.LINK_OPENED, Actor.VISITOR, link.subject());
    var basis = conditions.basis();
    var visit = visits.start(connection, link, basis);
    var remembered =
        isRemembered
            ? visits.remember(connection, link, basis, browser.remembered(grant))
            : Optional.<Started>empty();
    return shown(
        connection,
        link,
        conditions,
        visit.end(),
        new Issued(
            visit.token(),
            remembered.map(Started::token).orElse(null),
            remembered
                .map(started -> Duration.between(clock.instant(), started.end()))
                .orElse(null)));
  }

  // Typed References. TypedReferences answers the visitor, and ReferenceWork does the rest later.

  /**
   * How many codes that were typed with the Reference count for the lock of the link.
   *
   * <p>D-77, open: both ways count together, so twenty wrong codes lock the link, wherever they
   * were typed (FR-14, AD-12). To count them apart, this gives 0, and only {@link TypedReferences}
   * goes on asking {@link LinkTries#byReference}.
   *
   * @param isSettled see there. For whoever doesn't know whether another one is right
   */
  private int byReference(Connection connection, Link link, boolean isSettled) throws SQLException {
    return tries.byReference(
        connection, link, RequestRows.referenceOf(connection, link.subject()), isSettled, null);
  }

  /**
   * Wrong codes were typed with the Reference. When there were too many, that locks the link.
   *
   * @return false when it must be judged again later
   */
  boolean judgeByReference(Connection connection, UUID request) throws SQLException {
    var held = holdCurrent(connection, request);
    if (held.isEmpty() || !conditions(connection, held.get()).works()) {
      return true;
    }
    var link = held.get();
    return visits.judge(
        connection,
        link,
        byReference(connection, link, true),
        byReference(connection, link, false));
  }

  /** The one that works now, or would if it weren't locked. */
  private Optional<Link> holdCurrent(Connection connection, UUID request) throws SQLException {
    while (true) {
      var current = links.current(connection, request).map(Link::id);
      if (current.isEmpty()) {
        return Optional.empty();
      }
      var held = links.hold(connection, current.get());
      // Another one can have taken its place during the wait. Nobody ends it while it is held.
      if (links.current(connection, request).map(Link::id).equals(current)) {
        return held;
      }
    }
  }

  /** Asked while the link is held. */
  interface Claim {
    /** False when the code was sent already. */
    boolean take(Connection connection) throws SQLException;
  }

  /**
   * Sends a code because somebody typed the Reference, unless the link doesn't work now, there were
   * enough codes, or so many wrong ones that this one would open nothing. Nobody hears which it
   * was.
   *
   * @param code null when none is prepared yet
   * @return whether it needs one. Nothing has changed then, and nothing was claimed
   */
  boolean sendByReference(Connection connection, UUID request, NewCode code, Claim claim)
      throws SQLException {
    var link = holdCurrent(connection, request);
    if (code != null && !claim.take(connection)) {
      return false;
    }
    if (link.isPresent()
        && !tries.areTooMany(connection, link.get(), byReference(connection, link.get(), false))
        && sendCode(connection, link.get(), link.get().codesSent(), NOBODY, code) == null) {
      return true;
    }
    if (code == null) {
      claim.take(connection);
    }
    return false;
  }

  /** For a job. It has no browser. */
  private static final Browser NOBODY =
      new Browser() {
        @Override
        public String visit(UUID link) {
          return null;
        }

        @Override
        public String remembered(UUID link) {
          return null;
        }
      };

  private static boolean isSent(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM transfers.request WHERE id = ? AND status = 'SENT'")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /**
   * One Request that is open in one browser, as a call finds it.
   *
   * @param scope of the practice that asks for the Record
   */
  public record OpenVisit(Caller.GrantHolder caller, PracticeScope scope) {}

  /**
   * Nothing unless this browser has this link open, and the link works at this moment and allows
   * this.
   *
   * @param visiting the token of the browser for this link, or null
   */
  public Optional<OpenVisit> find(UUID grant, String visiting, Action action) {
    return visiting == null
        ? Optional.empty()
        : UploadLinks.scopeOf(transactions, grant)
            .flatMap(scope ->
                run(
                    scope,
                    connection ->
                        allowed(connection, grant, visiting, action).isEmpty()
                            ? Optional.empty()
                            : Optional.of(visitOf(connection, grant, scope))));
  }

  private static OpenVisit visitOf(Connection connection, UUID grant, PracticeScope scope)
      throws SQLException {
    return new OpenVisit(
        new Caller.GrantHolder(
            grant, GrantPurpose.UPLOAD, PracticeStates.current(connection), true),
        scope);
  }

  /**
   * A Request that is open in this browser, while its link is held.
   *
   * @param practice who asks for the Record
   * @param end when the visit ends
   * @param isFinishing whether the time of the link is over, so that nothing new can begin
   * @param at the moment that decided about it. Whatever begins now begins then
   * @param link as it is at that moment
   */
  record Held(
      UUID request,
      LinkConditions.Practice practice,
      Instant end,
      boolean isFinishing,
      Instant at,
      Link link) {}

  /**
   * For whatever the visitor does with the Request. Nothing unless the visit goes on, the link
   * works and the gate allows it, all of it at this moment. Whoever changes something holds the
   * practice before.
   */
  Optional<Held> held(Connection connection, OpenVisit visit, String visiting, Action action)
      throws SQLException {
    var grant = visit.caller().grant();
    var held = allowed(connection, grant, visiting, action);
    return held.isPresent()
            && gate.decide(visitOf(connection, grant, visit.scope()).caller(), action)
                == Decision.ALLOWED
        ? held
        : Optional.empty();
  }

  /** A link for missing files allows only what its list names. */
  private Optional<Held> allowed(Connection connection, UUID grant, String visiting, Action action)
      throws SQLException {
    return held(connection, grant, visiting)
        .filter(held -> MissingFiles.allows(held.link(), action));
  }

  private Optional<Held> held(Connection connection, UUID grant, String visiting)
      throws SQLException {
    var link = links.hold(connection, grant);
    // Everything is held now, so this one moment decides, and not one from before the wait.
    var at = clock.instant();
    if (link.isPresent() && !link.get().isTimeOver() && !link.get().until().isAfter(at)) {
      link = links.find(connection, grant);
    }
    // Whoever only knows an ID changes nothing, so the visit comes first.
    if (link.isEmpty() || !visits.isKnown(connection, grant, visiting, null)) {
      return Optional.empty();
    }
    var found = link.get();
    var conditions = conditions(connection, found);
    return conditions.works()
        ? visits
            .endOf(connection, grant, visiting, conditions.basis())
            .map(end ->
                new Held(
                    found.subject(),
                    conditions.practice(),
                    end,
                    conditions.state() == LinkState.FINISHING,
                    at,
                    found))
        : Optional.empty();
  }

  /**
   * How much time is left, or nothing when the visit has ended.
   *
   * @param isActivity whether the visitor did something. The page also asks by itself
   */
  public Optional<TimeLeft> look(OpenVisit visit, String visiting, boolean isActivity) {
    return run(
        visit.scope(),
        connection -> {
          var grant = visit.caller().grant();
          var held = held(connection, grant, visiting);
          if (held.isEmpty()) {
            return Optional.empty();
          }
          var end =
              isActivity
                  ? visits.stay(connection, links.hold(connection, grant).orElseThrow(), visiting)
                  : Optional.of(held.get().end());
          return end.isEmpty()
              ? Optional.empty()
              : Optional.of(visits.timeLeft(connection, end.get()));
        });
  }

  /** The visitor closes this one Request in this browser. Nothing happens when it isn't open. */
  public void leave(UUID grant, String visiting) {
    if (visiting == null) {
      return;
    }
    UploadLinks.scopeOf(transactions, grant)
        .ifPresent(scope ->
            run(
                scope,
                connection -> {
                  var link = links.hold(connection, grant);
                  if (link.isPresent()) {
                    LinkVisits.leave(connection, link.get(), visiting);
                  }
                  return null;
                }));
  }

  /**
   * Staff let a locked link be used again. The visitor needs a new code: nothing that was open
   * before comes back.
   *
   * @param lockedAt as the page showed it, so that an old page never undoes a later lock
   */
  public UnlockResult unlock(PracticeScope scope, SignedIn who, UUID request, Instant lockedAt) {
    return run(
        scope,
        connection -> {
          PracticeLock.hold(connection, clock, who, Action.UNLOCK_LINK);
          var pack = RequestRows.packOf(connection, request);
          if (pack.isEmpty()) {
            return UnlockResult.NOT_FOUND;
          }
          PackRows.hold(connection, pack.get());
          var current = links.current(connection, request);
          var link =
              current.isEmpty()
                  ? Optional.<Link>empty()
                  : links.hold(connection, current.get().id());
          // The time of the session can have ended in the wait.
          PracticeLock.check(connection, clock, who, Action.UNLOCK_LINK);
          if (link.isEmpty()) {
            return UnlockResult.CHANGED;
          }
          if (link.get().lockedAt() == null) {
            // Again, because the answer was lost, or a colleague did it.
            return link.get().unlockedAt() == null ? UnlockResult.CHANGED : UnlockResult.DONE;
          }
          // It could open nothing afterwards when it is over or its address isn't confirmed now.
          // Whoever began in time can still finish with it, and gets no more time by this.
          if (!link.get().lockedAt().equals(lockedAt)
              || LinkConditions.of(connection, gate, link.get(), clock.instant()).state()
                  != LinkState.LOCKED) {
            return UnlockResult.CHANGED;
          }
          visits.unlock(connection, link.get(), who.person());
          return UnlockResult.DONE;
        });
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, WHAT, work);
  }
}
