package com.filesacross.core.pages;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.access.Grants.TimeLeft;
import com.filesacross.core.access.LinkTries;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.Lookups.PageOfPractice;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.AustralianState;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.Detail.OfPractice;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.pages.PublicPageOverview.Address;
import com.filesacross.core.practices.PhoneNumber;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.SecretToken;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * The public page of a practice: switching it on and off, its addresses, and opening it (AD-12).
 *
 * <p>An address is stored when a page is switched on for the first time, and never given away
 * again. So a practice can't reserve one, and can't change it either.
 *
 * <p>Strangers open pages. Whatever they try, a page that can't be used has one answer, after the
 * same questions to the database: {@link #usable} asks them all before anything is decided, also
 * for an address that nobody has.
 */
@ApplicationScoped
public class PublicPages {

  /** No practice can have this ID. The database refuses it everywhere. */
  private static final UUID NOBODY = new UUID(0, 0);

  private static final PageOfPractice NO_PAGE =
      new PageOfPractice(NOBODY, PracticeScope.of(NOBODY));

  /** For one practice within a day. Far more than anybody needs, so it stops only programs. */
  static final int MOST_REFUSED = 30;

  private static final Duration DAY = Duration.ofDays(1);

  /** Of all connections to the database, strangers never have more for their slow questions. */
  public static final int AT_ONCE = 4;

  private static final Duration LONGEST_WAIT = Duration.ofSeconds(1);

  private final Transactions transactions;
  private final Gate gate;
  private final PublicPagesSwitch pagesSwitch;
  private final ReservedAddresses reserved;
  private final History history;
  private final Clock clock;
  private final Semaphore places = new Semaphore(AT_ONCE, true);

  public PublicPages(
      Transactions transactions,
      Gate gate,
      PublicPagesSwitch pagesSwitch,
      PublicBodies bodies,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.gate = gate;
    this.pagesSwitch = pagesSwitch;
    this.reserved = new ReservedAddresses(bodies);
    this.history = history;
    this.clock = clock;
  }

  /**
   * What a visitor sees.
   *
   * @param visit stays the same until the visit is over. What was typed before belongs to it
   * @param name the last checked one, as the next one
   * @param phone as people write it
   * @param colour that the practice chose, or null
   * @param mostRecipients how many one form can name
   * @param codesPerHour how many codes one email address can get
   */
  public record Shown(
      UUID page,
      UUID visit,
      String name,
      String phone,
      String colour,
      int mostRecipients,
      int codesPerHour,
      TimeLeft time) {}

  /**
   * @param token which only this browser gets, for this page alone. The one before opens nothing
   */
  public record Opened(Shown shown, String token) {

    /** Never the token. */
    @Override
    public String toString() {
      return "Opened " + shown.page();
    }
  }

  /** What a browser holds for the pages that it has open. */
  @FunctionalInterface
  public interface Browser {
    /** The token for this page, or null. */
    String token(UUID page);
  }

  /**
   * A page that is open in this browser, and can be used.
   *
   * @param id as above
   */
  public record Visit(UUID id, Caller.PageVisitor caller, PracticeScope scope) {}

  /**
   * Opens a page, or opens it again. Nothing when it can't be used, whatever the reason.
   *
   * @param typed the part of the address after {@code /p/}, or null
   */
  public Optional<Opened> open(String typed, Browser browser) {
    var address = PublicPageAddress.opened(typed);
    if (address.isEmpty()) {
      return Optional.empty();
    }
    var found =
        transactions
            .run(PracticeScope.NONE, connection -> Lookups.publicPage(connection, address.get()))
            .orElse(NO_PAGE);
    return transactions.run(
        found.scope(),
        connection -> {
          var usable = usable(connection, found.page());
          if (usable.isEmpty()) {
            return Optional.empty();
          }
          var page = found.page();
          var now = clock.instant();
          var started = PageVisits.start(connection, page, browser.token(page), now);
          return Optional.of(
              new Opened(shown(connection, usable.get(), now, started.end()), started.token()));
        });
  }

  /**
   * The page that a browser has open, for everything that it does there. Nothing when it can't be
   * used any more, or isn't open in this browser.
   *
   * @param page or null
   * @param browser its token for this page, or null
   */
  public Optional<Visit> find(UUID page, String browser) {
    if (browser == null) {
      return Optional.empty();
    }
    var found =
        transactions
            .run(
                PracticeScope.NONE,
                connection -> Lookups.pageVisit(connection, page, SecretToken.hash(browser)))
            .orElse(NO_PAGE);
    return transactions.run(
        found.scope(),
        connection -> {
          var open = PageVisits.open(connection, found.page(), browser, clock.instant());
          var usable = usable(connection, found.page());
          return usable.flatMap(one -> open.map(id -> new Visit(id, one.caller(), found.scope())));
        });
  }

  /**
   * The visitor did something, so the time begins again, but never for longer than a visit can
   * last. Nothing as above.
   */
  public Optional<Shown> goOn(Visit visit, String browser) {
    return transactions.run(
        visit.scope(),
        connection -> {
          var page = visit.caller().page();
          var usable = usable(connection, page);
          var now = clock.instant();
          if (usable.isEmpty()) {
            return Optional.empty();
          }
          var end = PageVisits.stay(connection, page, browser, now);
          return end.isPresent()
              ? Optional.of(shown(connection, usable.get(), now, end.get()))
              : Optional.empty();
        });
  }

  /**
   * Strangers can ask slow questions as often as they like. So only a few of them use the database
   * at the same moment, and the others wait here, before they take a connection that everybody else
   * needs. Whoever waits too long can try again later.
   *
   * @param work all of it, also what is counted
   */
  public <T> T withPlace(Supplier<T> work) {
    try {
      if (!places.tryAcquire(LONGEST_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
        throw new TemporarilyUnavailableException("Too many public pages are asking");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new TemporarilyUnavailableException("Interrupted while waiting", e);
    }
    try {
      return work.get();
    } finally {
      places.release();
    }
  }

  /**
   * What a visitor wants from a page, as long as it is still open and can be used: both are asked
   * in the same transaction. It counts as doing something, as above, and nothing else is written.
   *
   * <p>The visit is asked before the work, and goes on only after it, so that slow work never holds
   * it. When it ended meanwhile, there is no answer either.
   *
   * @param action what it is, for the gate
   * @param work nobody holds the practice for it
   * @return nothing as above
   */
  public <T> Optional<T> use(
      Visit visit, String browser, Action action, Transactions.Work<T> work) {
    return LimitedTime.run(
        transactions,
        visit.scope(),
        "The public page",
        connection -> {
          var page = visit.caller().page();
          var usable = usable(connection, page);
          if (usable.isEmpty()
              || gate.decide(usable.get().caller(), action) != Decision.ALLOWED
              || PageVisits.open(connection, page, browser, clock.instant()).isEmpty()) {
            return Optional.empty();
          }
          var done = work.run(connection);
          return PageVisits.stay(connection, visit.id(), clock.instant())
              ? Optional.of(done)
              : Optional.empty();
        });
  }

  /** A page on which a visitor changes something, as long as the transaction lasts. */
  public final class OpenPage {
    private final Connection connection;
    private final Visit visit;
    private final Caller.PageVisitor caller;
    private boolean stays;

    private OpenPage(Connection connection, Visit visit, Caller.PageVisitor caller) {
      this.connection = connection;
      this.visit = visit;
      this.caller = caller;
    }

    /** Whether the gate allows it to somebody who confirmed the address on the form. */
    public boolean allowsWhenConfirmed(Action action) {
      return gate.decide(new Caller.PageVisitor(caller.page(), caller.practice(), true), action)
          == Decision.ALLOWED;
    }

    /**
     * From here on the visit is held, and it counts as doing something. When it ended meanwhile,
     * everything is undone.
     *
     * <p>{@link #change} does it at the end. Work that holds something that comes after the visit
     * does it before that.
     */
    public void stay() throws SQLException {
      if (!stays && !PageVisits.stay(connection, visit.id(), clock.instant())) {
        throw new NotOpenException();
      }
      stays = true;
    }

    /** Undoes everything. Whoever asked hears the same as for every page that can't be used. */
    public RuntimeException close() {
      return new NotOpenException();
    }
  }

  /** So that nothing of the same transaction stays. */
  private static final class NotOpenException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    NotOpenException() {
      super("The page isn't open any more", null, false, false);
    }
  }

  /** What changes something. */
  @FunctionalInterface
  public interface Change<T> {
    T run(Connection connection, OpenPage page) throws SQLException;
  }

  /**
   * As {@link #use}, for something that is stored. Either all of it is, or there is no answer. The
   * page is held, so that whoever switches it off waits for what began before, and nothing begins
   * afterwards. Many visitors can hold it at the same moment. Nobody holds the practice.
   *
   * @return nothing as above
   */
  public <T> Optional<T> change(Visit visit, String browser, Action action, Change<T> work) {
    try {
      return LimitedTime.run(
          transactions,
          visit.scope(),
          "The public page",
          connection -> {
            var page = visit.caller().page();
            LinkTries.shareText(connection, lockOf(page));
            var usable = usable(connection, page);
            if (usable.isEmpty()
                || gate.decide(usable.get().caller(), action) != Decision.ALLOWED
                || PageVisits.open(connection, page, browser, clock.instant()).isEmpty()) {
              return Optional.empty();
            }
            var open = new OpenPage(connection, visit, usable.get().caller());
            var done = work.run(connection, open);
            open.stay();
            return Optional.of(done);
          });
    } catch (NotOpenException _) {
      return Optional.empty();
    }
  }

  private static String lockOf(UUID page) {
    return "filesacross public page " + page;
  }

  /** A page that visitors can use at this moment, with what they see of it. */
  private record Usable(Caller.PageVisitor caller, String name, String phone, String colour) {}

  /**
   * The one place that decides whether visitors can use a page. Everything is read before anything
   * is decided, so that the reason can't be told from what was asked.
   */
  private Optional<Usable> usable(Connection connection, UUID page) throws SQLException {
    var isOn = isOn(connection, page);
    var caller = new Caller.PageVisitor(page, PracticeStates.current(connection));
    var standing = Identities.standing(connection);
    var colour = colour(connection);
    var isAllowed = gate.decide(caller, Action.USE_PUBLIC_PAGE) == Decision.ALLOWED;
    if (!pagesSwitch.isOpen() || !isOn || !isAllowed) {
      return Optional.empty();
    }
    // The gate lets only a practice through that was checked once.
    var checked = standing.lastChecked().identity();
    return Optional.of(
        new Usable(caller, checked.name(), PhoneNumber.grouped(checked.phone()), colour));
  }

  private static boolean isOn(Connection connection, UUID page) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT is_on FROM core.public_page WHERE id = ?")) {
      question.setObject(1, page);
      try (var answer = question.executeQuery()) {
        return answer.next() && answer.getBoolean(1);
      }
    }
  }

  private static String colour(Connection connection) throws SQLException {
    try (var question = connection.prepareStatement("SELECT colour FROM core.practice");
        var answer = question.executeQuery()) {
      return answer.next() ? answer.getString(1) : null;
    }
  }

  private static Shown shown(
      Connection connection, Usable usable, Instant now, PageVisits.End visit) throws SQLException {
    var untilEnd = Duration.between(now, visit.end());
    var untilWarning = untilEnd.minus(SettingValues.time(connection, Setting.LINK_WARNING));
    return new Shown(
        usable.caller().page(),
        visit.visit(),
        usable.name(),
        usable.phone(),
        usable.colour(),
        SettingValues.count(connection, Setting.RECIPIENTS_PER_FORM),
        SettingValues.count(connection, Setting.PAGE_CODES_PER_ADDRESS),
        new TimeLeft(
            untilEnd, untilWarning.isNegative() ? Duration.ZERO : untilWarning, visit.canStay()));
  }

  /** For the practice itself. Another practice doesn't exist for its people. */
  public PublicPageOverview find(PracticeScope own) {
    return transactions.run(
        own,
        connection -> {
          var checked = Identities.standing(connection).lastChecked();
          var canChoose = pagesSwitch.isOpen() && checked != null && page(connection).isEmpty();
          return overview(connection, canChoose ? proposal(connection, null) : null);
        });
  }

  /** For the Super Admin. Nothing when there is no such practice. */
  public Optional<PublicPageOverview> findOf(UUID practice) {
    return scopeOf(practice)
        .map(scope -> transactions.run(scope, connection -> overview(connection, null)));
  }

  /**
   * The first time, this takes the address for good. Later it stays, so there is nothing to choose.
   *
   * @param version of the page that was shown, 0 when it was never on
   * @param typed the chosen address, or null when the page had one already
   */
  public PublicPageResult switchOn(
      PracticeScope own, SignedIn who, UUID practice, int version, String typed) {
    if (!pagesSwitch.isOpen()) {
      return new PublicPageResult.PagesClosed();
    }
    var wanted = TypedName.clean(typed);
    return trying(
        own,
        who.actor(),
        practice,
        wanted,
        connection -> {
          PracticeLock.hold(connection, clock, who, Action.SWITCH_PUBLIC_PAGE_ON);
          var page = page(connection);
          var chosen = chosen(connection);
          if (page.isPresent() && !wanted.isEmpty() && !wanted.equals(chosen)) {
            return new PublicPageResult.ChangedMeanwhile();
          }
          if (page.isPresent() && page.get().isOn()) {
            return new PublicPageResult.Done(overview(connection, null));
          }
          if (page.map(Page::version).orElse(0) != version) {
            return new PublicPageResult.ChangedMeanwhile();
          }
          if (page.isPresent()) {
            change(connection, page.get(), true);
          } else {
            checkLimit(connection, practice);
            take(connection, make(connection), wanted, null);
          }
          history.record(
              connection,
              HistoryEvent.PUBLIC_PAGE_SWITCHED_ON,
              who.actor(),
              practice,
              about(page.isPresent() ? chosen : wanted));
          return new PublicPageResult.Done(overview(connection, null));
        });
  }

  /**
   * What visitors have open stops at its next use. What one of them changes at this moment is
   * finished first, and whoever comes later waits for this, see {@link #change}. The practice is
   * held only after that, so nobody waits for strangers.
   */
  public PublicPageResult switchOff(PracticeScope own, SignedIn who, UUID practice, int version) {
    return LimitedTime.run(
        transactions,
        own,
        "Switching a public page off",
        connection -> {
          var before = page(connection);
          if (before.isPresent()) {
            LinkTries.holdText(connection, lockOf(before.get().id()));
          }
          PracticeLock.hold(connection, clock, who, Action.SWITCH_PUBLIC_PAGE_OFF);
          var page = page(connection);
          if (page.isEmpty() || !page.get().isOn()) {
            return new PublicPageResult.Done(overview(connection, null));
          }
          if (page.get().version() != version) {
            return new PublicPageResult.ChangedMeanwhile();
          }
          change(connection, page.get(), false);
          history.record(
              connection,
              HistoryEvent.PUBLIC_PAGE_SWITCHED_OFF,
              who.actor(),
              practice,
              about(chosen(connection)));
          return new PublicPageResult.Done(overview(connection, null));
        });
  }

  /**
   * Another address for a practice that has chosen one, by the Super Admin. All the others go on.
   * Nothing when there is no such practice.
   */
  public Optional<PublicPageResult> addAddress(SignedIn superAdmin, UUID practice, String typed) {
    return scopeOf(practice)
        .map(scope ->
            pagesSwitch.isOpen()
                ? addAddress(scope, superAdmin, practice, TypedName.clean(typed))
                : new PublicPageResult.PagesClosed());
  }

  private PublicPageResult addAddress(
      PracticeScope scope, SignedIn superAdmin, UUID practice, String wanted) {
    var actor = Actor.person(superAdmin.person());
    return trying(
        scope,
        actor,
        practice,
        wanted,
        connection -> {
          PracticeLock.hold(connection, clock, superAdmin, Action.ADD_PUBLIC_PAGE_ADDRESS);
          var page = page(connection);
          if (page.isEmpty()) {
            return new PublicPageResult.ChangedMeanwhile();
          }
          var addresses = addresses(connection).stream().map(Address::address).toList();
          if (addresses.contains(wanted)) {
            return new PublicPageResult.Done(overview(connection, null));
          }
          var likeness = PublicPageAddress.likeness(wanted);
          if (PublicPageAddress.hasShape(wanted)
              && addresses.stream().map(PublicPageAddress::likeness).anyMatch(likeness::equals)) {
            return new PublicPageResult.OpensAlready();
          }
          checkLimit(connection, practice);
          take(connection, page.get().id(), wanted, superAdmin.person());
          history.record(
              connection, HistoryEvent.PUBLIC_PAGE_ADDRESS_ADDED, actor, practice, about(wanted));
          return new PublicPageResult.Done(overview(connection, null));
        });
  }

  /** So that nothing else of the same transaction stays. */
  private static final class RefusedAddressException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final boolean isMisshapen;

    RefusedAddressException(boolean isMisshapen) {
      super("The address can't be used");
      this.isMisshapen = isMisshapen;
    }
  }

  /** The same when too many were refused before this one. */
  private static final class LimitException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final transient Instant nextAt;

    LimitException(Instant nextAt) {
      super("Too many addresses were refused");
      this.nextAt = nextAt;
    }
  }

  /** The practice is held, so what was refused at the same moment counts already. */
  private void checkLimit(Connection connection, UUID practice) throws SQLException {
    var refused = List.of(HistoryEvent.PUBLIC_PAGE_ADDRESS_REFUSED);
    var nextAt =
        History.nthLast(connection, practice, refused, MOST_REFUSED).map(last -> last.plus(DAY));
    if (nextAt.isPresent() && clock.instant().isBefore(nextAt.get())) {
      throw new LimitException(nextAt.get());
    }
  }

  /** What is refused changes nothing, and is counted in a transaction of its own. */
  private PublicPageResult trying(
      PracticeScope scope,
      Actor actor,
      UUID practice,
      String wanted,
      Transactions.Work<PublicPageResult> work) {
    try {
      return transactions.run(scope, work);
    } catch (RefusedAddressException refused) {
      return refused(scope, actor, practice, wanted, refused.isMisshapen);
    } catch (LimitException limit) {
      return new PublicPageResult.Limit(limit.nextAt);
    }
  }

  private PublicPageResult refused(
      PracticeScope scope, Actor actor, UUID practice, String wanted, boolean isMisshapen) {
    try {
      transactions.run(
          scope,
          connection -> {
            PracticeLock.hold(connection);
            checkLimit(connection, practice);
            history.record(connection, HistoryEvent.PUBLIC_PAGE_ADDRESS_REFUSED, actor, practice);
            return null;
          });
    } catch (LimitException limit) {
      return new PublicPageResult.Limit(limit.nextAt);
    }
    // Nobody is held for it, because it asks for many.
    return new PublicPageResult.AddressRefused(
        isMisshapen, transactions.run(scope, connection -> proposal(connection, wanted)));
  }

  /**
   * Two practices can want the same at the same moment. The database gives it to one, and the other
   * one waits for that.
   */
  private void take(Connection connection, UUID page, String address, UUID by) throws SQLException {
    if (!PublicPageAddress.hasShape(address)) {
      throw new RefusedAddressException(true);
    }
    if (reserved.isIn(address)) {
      throw new RefusedAddressException(false);
    }
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.public_page_address (address, page_id, added_at, added_by)
            VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING\
            """)) {
      change.setString(1, address);
      change.setObject(2, page);
      change.setObject(3, clock.instant().atOffset(ZoneOffset.UTC));
      change.setObject(4, by, java.sql.Types.OTHER);
      if (change.executeUpdate() == 0) {
        throw new RefusedAddressException(false);
      }
    }
  }

  private UUID make(Connection connection) throws SQLException {
    var now = clock.instant();
    var id = Ids.next(now);
    try (var change =
        connection.prepareStatement(
            "INSERT INTO core.public_page (id, is_on, switched_at) VALUES (?, true, ?)")) {
      change.setObject(1, id);
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
      return id;
    }
  }

  private void change(Connection connection, Page page, boolean isOn) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.public_page SET is_on = ?, switched_at = ?, version = version + 1
            WHERE id = ?\
            """)) {
      change.setBoolean(1, isOn);
      change.setObject(2, clock.instant().atOffset(ZoneOffset.UTC));
      change.setObject(3, page.id());
      change.executeUpdate();
    }
  }

  private static Detail about(String address) {
    return Detail.changed(OfPractice.PUBLIC_PAGE_ADDRESS, null, address);
  }

  private record Page(UUID id, boolean isOn, int version) {}

  /** That of the practice of the transaction. */
  private static Optional<Page> page(Connection connection) throws SQLException {
    try (var question =
            connection.prepareStatement("SELECT id, is_on, version FROM core.public_page");
        var answer = question.executeQuery()) {
      return answer.next()
          ? Optional.of(
              new Page(answer.getObject(1, UUID.class), answer.getBoolean(2), answer.getInt(3)))
          : Optional.empty();
    }
  }

  private static List<Address> addresses(Connection connection) throws SQLException {
    try (var question =
            connection.prepareStatement(
                """
                SELECT address, added_at, added_by IS NULL FROM core.public_page_address
                ORDER BY added_at DESC, added_by IS NULL, address\
                """);
        var answer = question.executeQuery()) {
      var addresses = new ArrayList<Address>();
      while (answer.next()) {
        addresses.add(
            new Address(
                answer.getString(1),
                answer.getObject(2, OffsetDateTime.class).toInstant(),
                answer.getBoolean(3)));
      }
      return List.copyOf(addresses);
    }
  }

  /** The one that the practice chose, or null. */
  private static String chosen(Connection connection) throws SQLException {
    return addresses(connection).stream()
        .filter(Address::isByPractice)
        .map(Address::address)
        .findFirst()
        .orElse(null);
  }

  /**
   * @param proposal or null
   */
  private PublicPageOverview overview(Connection connection, String proposal) throws SQLException {
    var page = page(connection);
    var standing = Identities.standing(connection);
    var checked = standing.lastChecked();
    return new PublicPageOverview(
        pagesSwitch.isOpen(),
        page.map(Page::isOn).orElse(false),
        page.map(Page::version).orElse(0),
        addresses(connection),
        PracticeStates.current(connection),
        standing.now(),
        checked == null ? null : checked.identity(),
        proposal);
  }

  /**
   * @param typed what was refused, or null for the first proposal
   * @return null when all are taken that could be proposed
   */
  private String proposal(Connection connection, String typed) throws SQLException {
    var standing = Identities.standing(connection);
    // Whoever gets here was checked once.
    var base = PublicPageAddress.baseOf(typed, standing.lastChecked().identity().name(), reserved);
    var state = state(connection);
    for (var round = 0; round < PublicPageAddress.ROUNDS; round++) {
      var proposals = PublicPageAddress.proposals(base, state, round, reserved);
      var taken = Lookups.takenAddresses(connection, proposals);
      var free = proposals.stream().filter(one -> !taken.contains(one)).findFirst();
      if (free.isPresent()) {
        return free.get();
      }
    }
    return null;
  }

  private static AustralianState state(Connection connection) throws SQLException {
    try (var question = connection.prepareStatement("SELECT state FROM core.practice");
        var answer = question.executeQuery()) {
      answer.next();
      var state = answer.getString(1);
      return state == null ? null : AustralianState.valueOf(state);
    }
  }

  private Optional<PracticeScope> scopeOf(UUID practice) {
    return transactions.run(
        PracticeScope.NONE, connection -> Lookups.practice(connection, practice));
  }
}
