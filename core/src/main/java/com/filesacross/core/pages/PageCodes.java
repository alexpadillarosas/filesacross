package com.filesacross.core.pages;

import com.filesacross.core.access.AccessCodes;
import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.access.LinkTries;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.ClosedSecret;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.gate.Action;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.practices.PhoneNumber;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.EmailAddress;
import jakarta.enterprise.context.ApplicationScoped;
import java.net.InetAddress;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Codes that confirm the email address on the form of a public page (AD-12). A code belongs to one
 * visit, one form and one address. It is no {@link AccessCodes}: a stranger has no grant, and
 * nothing here uses up what an Old Practice or the practice itself can get.
 *
 * <p>Whoever asks learns nothing about an address. When it got as many codes as it may, the answer
 * and every step are the same, and only the email doesn't leave. Nobody asks here whether an
 * address exists or sent an email back, so one leaves for those too.
 *
 * <p>Everything is counted first, in a transaction without a practice that is saved before anything
 * is compared or sent. So many at the same moment are never more than a limit, and whatever fails
 * in between counts. There are no names there, only hashes. Nobody ever holds the practice here.
 *
 * <p>Locks are taken in the order address, browser, network, wide network, page, all pages. In the
 * transaction of the practice it is the page, the visit, the codes, and then what was confirmed.
 */
@ApplicationScoped
public class PageCodes {

  /** At most this many go at once, so that nothing is held for long. */
  public static final int MOST_AT_ONCE = 5_000;

  /** In which a confirmed address can be used. */
  static final Duration CONFIRMED = Duration.ofHours(1);

  private static final Duration HOUR = Duration.ofHours(1);
  private static final Duration DAY = Duration.ofDays(1);

  private static final int DIFFERENT_CODES = 1_000_000;

  /** More than any browser can have at once, so that comparing them is always the same work. */
  private static final int MOST_COMPARED = Setting.PAGE_CODES_PER_BROWSER.highest();

  /** Takes the place of a code that isn't there. No digits have this hash. */
  private static final Stored NONE = new Stored(new UUID(0, 0), new byte[32], new byte[32], 0);

  private static final SecureRandom RANDOM = new SecureRandom();

  private final Transactions transactions;
  private final PublicPages pages;
  private final LinkKeys keys;
  private final Outbox outbox;
  private final Clock clock;

  public PageCodes(
      Transactions transactions, PublicPages pages, LinkKeys keys, Outbox outbox, Clock clock) {
    this.transactions = transactions;
    this.pages = pages;
    this.keys = keys;
    this.outbox = outbox;
    this.clock = clock;
  }

  /** What became of asking for a code. */
  public sealed interface Asked {

    /**
     * What everybody hears, also when no email leaves.
     *
     * @param life how long a code works
     * @param mostPerHour how many one address can get
     */
    record Done(Duration life, int mostPerHour) implements Asked {}

    /** It can't be an address. That says nothing about anybody. */
    record WrongAddress() implements Asked {}

    /** Too many by this browser, from this network, for this page or for all of them. */
    record TooMany() implements Asked {}
  }

  /** What became of a typed code. */
  public sealed interface Entered {

    record Right() implements Entered {}

    /** Whatever the reason: it never was one, it is over, was used, or is for something else. */
    record Wrong() implements Entered {}

    /**
     * This browser or network had too many wrong ones.
     *
     * @param left until they can go on
     */
    record Blocked(Duration left) implements Entered {}
  }

  /**
   * An address that was confirmed for one form.
   *
   * @param pack the ID of what will be signed with it, the same each time
   */
  public record Confirmation(UUID id, UUID pack) {}

  private record Stored(UUID id, byte[] address, byte[] hash, int keyVersion) {}

  private record NewCode(UUID id, byte[] hash, int keyVersion, ClosedSecret closed) {}

  /**
   * Emails a code. Nothing when the page isn't open in this browser any more, or can't be used.
   *
   * @param form its own ID, which the page made up
   */
  public Optional<Asked> ask(
      PublicPages.Visit visit, String browser, UUID form, String typed, InetAddress network) {
    var address = EmailAddress.of(typed);
    if (address.isEmpty()) {
      return pages.withPlace(
          () -> pages.use(visit, browser, Action.ASK_FOR_PAGE_CODE, _ -> new Asked.WrongAddress()));
    }
    var mailbox = keys.hashesOfPageAddress(address.get().mailbox());
    var counted = pages.withPlace(() -> countAsked(visit, network, mailbox));
    if (counted == CountedAs.TOO_MANY) {
      return Optional.of(new Asked.TooMany());
    }
    // Also when it isn't sent, because this can take time. And without a place, because it calls
    // another service, and needs no connection.
    var code = prepare();
    var hash = keys.hashesOfPageAddress(address.get().value()).getFirst();
    return pages.withPlace(() ->
        pages.change(
            visit,
            browser,
            Action.ASK_FOR_PAGE_CODE,
            (connection, _) ->
                send(
                    connection,
                    visit,
                    form,
                    address.get().value(),
                    hash,
                    code,
                    counted == CountedAs.SENT)));
  }

  private enum CountedAs {
    SENT,
    /** The address had as many as it may. */
    NOT_SENT,
    TOO_MANY
  }

  /**
   * What is counted besides an address, each with every key of this server.
   *
   * @param wide or null, when the network has none
   */
  private record From(
      List<byte[]> browser, List<byte[]> network, List<byte[]> wide, List<byte[]> page) {}

  private From from(PublicPages.Visit visit, InetAddress network) {
    return new From(
        keys.hashesOfPageVisit(visit.id()),
        keys.hashesOfPageNetwork(network),
        keys.hashesOfPageWideNetwork(network).orElse(null),
        keys.hashesOfPage(visit.caller().page()));
  }

  private CountedAs countAsked(PublicPages.Visit visit, InetAddress network, List<byte[]> address) {
    var from = from(visit, network);
    return LimitedTime.run(
        transactions,
        PracticeScope.NONE,
        "Counting a code",
        connection -> {
          hold(connection, "address", address.getFirst());
          holdCaller(connection, from);
          hold(connection, "page", from.page().getFirst());
          LinkTries.holdText(connection, "filesacross codes of all pages");
          // All of them each time, so that nothing tells which one it was.
          var isOver =
              isOver(connection, "browser_hash", from.browser(), Setting.PAGE_CODES_PER_BROWSER);
          isOver |=
              isOver(connection, "network_hash", from.network(), Setting.PAGE_CODES_PER_NETWORK);
          if (from.wide() != null) {
            isOver |=
                isOver(
                    connection,
                    "wide_network_hash",
                    from.wide(),
                    Setting.PAGE_CODES_PER_WIDE_NETWORK);
          }
          isOver |= isOver(connection, "page_hash", from.page(), Setting.PAGE_CODES_PER_PAGE);
          isOver |= areOverInAll(connection);
          var isAddressOver = isAddressOver(connection, address);
          if (isOver) {
            return CountedAs.TOO_MANY;
          }
          add(connection, "ASK", isAddressOver ? null : address.getFirst(), from);
          return isAddressOver ? CountedAs.NOT_SENT : CountedAs.SENT;
        });
  }

  private static void holdCaller(Connection connection, From from) throws SQLException {
    hold(connection, "browser", from.browser().getFirst());
    hold(connection, "network", from.network().getFirst());
    if (from.wide() != null) {
      hold(connection, "wide network", from.wide().getFirst());
    }
  }

  private boolean isOver(Connection connection, String column, List<byte[]> hashes, Setting most)
      throws SQLException {
    return countOf(connection, column, hashes, clock.instant().minus(HOUR))
        >= SettingValues.count(connection, most);
  }

  private boolean areOverInAll(Connection connection) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT count(*) FROM core.page_try WHERE what = 'ASK' AND made_at > ?")) {
      setTime(question, 1, clock.instant().minus(HOUR));
      return number(question) >= SettingValues.count(connection, Setting.PAGE_CODES_OF_ALL);
    }
  }

  private boolean isAddressOver(Connection connection, List<byte[]> address) throws SQLException {
    var now = clock.instant();
    return countOf(connection, "address_hash", address, now.minus(HOUR))
            >= SettingValues.count(connection, Setting.PAGE_CODES_PER_ADDRESS)
        | countOf(connection, "address_hash", address, now.minus(DAY))
            >= SettingValues.count(connection, Setting.PAGE_CODES_PER_ADDRESS_PER_DAY);
  }

  private static int countOf(
      Connection connection, String column, List<byte[]> hashes, Instant since)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT count(*) FROM core.page_try WHERE what = 'ASK' AND %s = ANY (?) AND made_at > ?"
                .formatted(column))) {
      setHashes(question, 1, hashes);
      setTime(question, 2, since);
      return number(question);
    }
  }

  private static int number(PreparedStatement question) throws SQLException {
    try (var answer = question.executeQuery()) {
      answer.next();
      return answer.getInt(1);
    }
  }

  /**
   * @param what {@code ASK} or {@code CODE}
   * @param address or null
   */
  private UUID add(Connection connection, String what, byte[] address, From from)
      throws SQLException {
    var now = clock.instant();
    var id = Ids.next(now);
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.page_try (id, what, address_hash, browser_hash, network_hash,
              wide_network_hash, page_hash, made_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, id);
      change.setString(2, what);
      change.setBytes(3, address);
      change.setBytes(4, from.browser().getFirst());
      change.setBytes(5, from.network().getFirst());
      change.setBytes(6, from.wide() == null ? null : from.wide().getFirst());
      change.setBytes(7, from.page().getFirst());
      setTime(change, 8, now);
      change.executeUpdate();
      return id;
    }
  }

  private NewCode prepare() {
    var digits = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(DIFFERENT_CODES));
    var id = Ids.next(clock.instant());
    var version = keys.versionForPageCodes();
    return new NewCode(
        id,
        keys.hashOfPageCode(id, digits, version).orElseThrow(),
        version,
        outbox.close(digits.substring(0, 3) + " " + digits.substring(3)));
  }

  /**
   * @param leaves whether the email is sent. Otherwise its time is over already, so that it goes as
   *     if it came too late, and so does the code, which nobody will ever have
   */
  private Asked send(
      Connection connection,
      PublicPages.Visit visit,
      UUID form,
      String address,
      byte[] addressHash,
      NewCode code,
      boolean leaves)
      throws SQLException {
    var now = clock.instant();
    var life = SettingValues.time(connection, Setting.PAGE_CODE);
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.page_code (id, visit_id, form_id, address_hash, code_hash, key_version,
              made_at, ends_at, ended_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, code.id());
      change.setObject(2, visit.id());
      change.setObject(3, form);
      change.setBytes(4, addressHash);
      change.setBytes(5, code.hash());
      change.setInt(6, code.keyVersion());
      setTime(change, 7, now);
      setTime(change, 8, now.plus(life));
      change.setObject(9, leaves ? null : now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
    // The page can be used, so the practice was checked once.
    var practice = Identities.standing(connection).lastChecked().identity();
    outbox.add(
        connection,
        Outbox.Subject.pageCode(code.id()),
        Wordings.letter(
            connection,
            Template.PAGE_CODE,
            Map.of(
                Field.PRACTICE_NAME,
                practice.name(),
                Field.PHONE,
                PhoneNumber.grouped(practice.phone()),
                Field.MINUTES,
                Letter.minutes(life.toMinutes()))),
        address,
        code.closed(),
        leaves ? now.plus(life) : now);
    return new Asked.Done(life, SettingValues.count(connection, Setting.PAGE_CODES_PER_ADDRESS));
  }

  /**
   * @param left until this one can go on, or null
   */
  private record CountedTry(UUID id, Duration left) {}

  /**
   * Compares a code. It is counted as a wrong one before that, and taken back when it was right.
   * The right one ends all others of this form, so each is good for one signature only. Typed once
   * more, it is still right, and confirms nothing again: the answer can have been lost.
   *
   * @return nothing as above
   */
  public Optional<Entered> enter(
      PublicPages.Visit visit,
      String browser,
      UUID form,
      String typedAddress,
      String typedCode,
      InetAddress network) {
    return pages.withPlace(() -> {
      var digits = AccessCodes.digitsIn(typedCode);
      var address = EmailAddress.of(typedAddress);
      if (digits.isEmpty() || address.isEmpty()) {
        return pages.use(visit, browser, Action.ENTER_PAGE_CODE, _ -> new Entered.Wrong());
      }
      var counted = countTry(visit, network);
      if (counted.id() == null) {
        return Optional.of(new Entered.Blocked(counted.left()));
      }
      var hashes = keys.hashesOfPageAddress(address.get().value());
      return pages.change(
          visit,
          browser,
          Action.ENTER_PAGE_CODE,
          (connection, page) -> {
            page.stay();
            var right = right(open(connection, visit.id(), form), hashes, digits.get());
            // Asked each time, for the same work.
            var before = right(confirmed(connection, visit.id(), form), hashes, digits.get());
            if (right.isEmpty() && before.isEmpty()) {
              return new Entered.Wrong();
            }
            if (right.isPresent()) {
              confirm(connection, visit.id(), form, hashes.getFirst(), right.get());
            }
            takeBack(connection, counted.id());
            return new Entered.Right();
          });
    });
  }

  /** Without an ID when this browser or network must wait. Then it wasn't counted. */
  private CountedTry countTry(PublicPages.Visit visit, InetAddress network) {
    var from = from(visit, network);
    return LimitedTime.run(
        transactions,
        PracticeScope.NONE,
        "Counting a code",
        connection -> {
          holdCaller(connection, from);
          var limits = new ArrayList<LinkTries.Limit>();
          limits.add(wrong(connection, "browser_hash", from.browser(), Setting.WRONG_PAGE_CODES));
          limits.add(
              wrong(
                  connection, "network_hash", from.network(), Setting.WRONG_PAGE_CODES_BY_NETWORK));
          if (from.wide() != null) {
            limits.add(
                wrong(
                    connection,
                    "wide_network_hash",
                    from.wide(),
                    Setting.WRONG_PAGE_CODES_BY_WIDE_NETWORK));
          }
          var until = LinkTries.strictest(limits).blockedUntil();
          return until == null
              ? new CountedTry(add(connection, "CODE", null, from), null)
              : new CountedTry(null, Duration.between(clock.instant(), until));
        });
  }

  private LinkTries.Limit wrong(
      Connection connection, String column, List<byte[]> hashes, Setting setting)
      throws SQLException {
    var most = SettingValues.count(connection, setting);
    var pause = SettingValues.time(connection, Setting.PAGE_CODE_BLOCK);
    try (var question =
        connection.prepareStatement(
            """
            SELECT made_at FROM core.page_try WHERE what = 'CODE' AND %s = ANY (?)
            ORDER BY made_at DESC LIMIT ?\
            """
                .formatted(column))) {
      setHashes(question, 1, hashes);
      question.setInt(2, most);
      return LinkTries.limit(question, most, pause, clock.instant());
    }
  }

  private List<Stored> open(Connection connection, UUID visit, UUID form) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, address_hash, code_hash, key_version FROM core.page_code
            WHERE visit_id = ? AND form_id = ? AND ended_at IS NULL AND ends_at > ?
            ORDER BY id FOR UPDATE\
            """)) {
      question.setObject(1, visit);
      question.setObject(2, form);
      setTime(question, 3, clock.instant());
      return stored(question);
    }
  }

  /** The codes that confirmed something for this form which nobody has used yet. */
  private List<Stored> confirmed(Connection connection, UUID visit, UUID form) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT code_id, address_hash, code_hash, key_version FROM core.page_confirmation
            WHERE visit_id = ? AND form_id = ? AND used_at IS NULL AND confirmed_at > ? ORDER BY id\
            """)) {
      question.setObject(1, visit);
      question.setObject(2, form);
      setTime(question, 3, clock.instant().minus(CONFIRMED));
      return stored(question);
    }
  }

  private static List<Stored> stored(PreparedStatement question) throws SQLException {
    try (var answer = question.executeQuery()) {
      var found = new ArrayList<Stored>();
      while (answer.next()) {
        found.add(
            new Stored(
                answer.getObject(1, UUID.class),
                answer.getBytes(2),
                answer.getBytes(3),
                answer.getInt(4)));
      }
      return found;
    }
  }

  /**
   * Always with the same work, whether there are any or not, and also after the right one. So the
   * time doesn't tell whether a code is over, or is for another address.
   */
  private Optional<Stored> right(List<Stored> codes, List<byte[]> address, String digits) {
    Stored right = null;
    for (var place = 0; place < Math.max(MOST_COMPARED, codes.size()); place++) {
      var code = place < codes.size() ? codes.get(place) : NONE;
      var isForAddress = false;
      for (var hash : address) {
        isForAddress |= MessageDigest.isEqual(hash, code.address());
      }
      if (isForAddress & MessageDigest.isEqual(hashOf(code, digits), code.hash())) {
        right = code;
      }
    }
    return Optional.ofNullable(right);
  }

  private byte[] hashOf(Stored code, String digits) {
    return keys.hashOfPageCode(code.id(), digits, code.keyVersion())
        // The key of this code is gone, so it can't be the right one.
        .or(() -> keys.hashOfPageCode(code.id(), digits, keys.versionForPageCodes()))
        .orElseThrow();
  }

  /** The visit is held. What was sent before brings a code that opens nothing any more. */
  private void confirm(Connection connection, UUID visit, UUID form, byte[] address, Stored code)
      throws SQLException {
    var now = clock.instant();
    var ended = new ArrayList<UUID>();
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.page_code SET ended_at = ?
            WHERE visit_id = ? AND form_id = ? AND ended_at IS NULL RETURNING id\
            """)) {
      setTime(change, 1, now);
      change.setObject(2, visit);
      change.setObject(3, form);
      try (var answer = change.executeQuery()) {
        while (answer.next()) {
          ended.add(answer.getObject(1, UUID.class));
        }
      }
    }
    for (var one : ended) {
      outbox.removeWaiting(connection, Outbox.Subject.pageCode(one));
    }
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.page_confirmation (id, visit_id, form_id, address_hash, pack_id,
              confirmed_at, code_id, code_hash, key_version)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, Ids.next(now));
      change.setObject(2, visit);
      change.setObject(3, form);
      change.setBytes(4, address);
      change.setObject(5, Ids.next(now));
      setTime(change, 6, now);
      change.setObject(7, code.id());
      change.setBytes(8, code.hash());
      change.setInt(9, code.keyVersion());
      change.executeUpdate();
    }
  }

  private static void takeBack(Connection connection, UUID counted) throws SQLException {
    try (var change = connection.prepareStatement("DELETE FROM core.page_try WHERE id = ?")) {
      change.setObject(1, counted);
      change.executeUpdate();
    }
  }

  /**
   * What this visit confirmed for a form with exactly this address, unless it was used or is too
   * old.
   *
   * @param isHeld whether nobody else may use it meanwhile. Then the visit must be held already
   */
  public Optional<Confirmation> confirmation(
      Connection connection, UUID visit, UUID form, EmailAddress address, boolean isHeld)
      throws SQLException {
    var hashes = keys.hashesOfPageAddress(address.value());
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, pack_id FROM core.page_confirmation
            WHERE visit_id = ? AND form_id = ? AND address_hash = ANY (?) AND used_at IS NULL
              AND confirmed_at > ?
            ORDER BY id DESC LIMIT 1\
            """
                + (isHeld ? " FOR UPDATE" : ""))) {
      question.setObject(1, visit);
      question.setObject(2, form);
      setHashes(question, 3, hashes);
      setTime(question, 4, clock.instant().minus(CONFIRMED));
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Confirmation(answer.getObject(1, UUID.class), answer.getObject(2, UUID.class)))
            : Optional.empty();
      }
    }
  }

  /**
   * The fingerprint of what this visit has signed already as this form, with whichever address.
   * Nothing when it hasn't.
   */
  public Optional<String> signed(Connection connection, UUID visit, UUID form) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT signed_fingerprint FROM core.page_confirmation
            WHERE visit_id = ? AND form_id = ? AND used_at IS NOT NULL LIMIT 1\
            """)) {
      question.setObject(1, visit);
      question.setObject(2, form);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(answer.getString(1)) : Optional.empty();
      }
    }
  }

  /**
   * Uses it up. False when it was used, or is gone.
   *
   * @param fingerprint of what was signed with it
   */
  public boolean use(Connection connection, Confirmation confirmation, String fingerprint)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.page_confirmation SET used_at = ?, signed_fingerprint = ?
            WHERE id = ? AND used_at IS NULL\
            """)) {
      setTime(change, 1, clock.instant());
      change.setString(2, fingerprint);
      change.setObject(3, confirmation.id());
      return change.executeUpdate() == 1;
    }
  }

  /**
   * Some of the codes of a practice that nobody can use any more, with their emails, and some of
   * what was confirmed long ago. What was signed with stays as long as its visit, because whoever
   * sends the same form again hears that it is signed. What somebody uses at this moment goes the
   * next time.
   *
   * @return how many of the one that there were more of. Fewer than {@link #MOST_AT_ONCE} when
   *     nothing is left that can go now
   */
  public static int deleteOld(Connection connection, Instant now) throws SQLException {
    var codes = new ArrayList<UUID>();
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.page_code WHERE id = ANY (ARRAY(
              SELECT id FROM core.page_code WHERE ends_at <= ? OR ended_at IS NOT NULL
              LIMIT ? FOR UPDATE SKIP LOCKED))
            RETURNING id\
            """)) {
      setTime(change, 1, now);
      change.setInt(2, MOST_AT_ONCE);
      try (var answer = change.executeQuery()) {
        while (answer.next()) {
          codes.add(answer.getObject(1, UUID.class));
        }
      }
    }
    Outbox.removePageCodes(connection, codes);
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.page_confirmation WHERE id = ANY (ARRAY(
              SELECT id FROM core.page_confirmation c WHERE confirmed_at <= ?
                AND (used_at IS NULL
                  OR NOT EXISTS (SELECT FROM core.page_visit v WHERE v.id = c.visit_id))
              LIMIT ? FOR UPDATE SKIP LOCKED))\
            """)) {
      setTime(change, 1, now.minus(CONFIRMED));
      change.setInt(2, MOST_AT_ONCE);
      return Math.max(codes.size(), change.executeUpdate());
    }
  }

  /**
   * Some of the counts that no limit needs any more, of all practices. Nobody writes one of them
   * again, so none is held first. When two servers do it at once, the second waits for the rows
   * that both found, and then deletes none of those again.
   */
  public static int deleteOldTries(Connection connection, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.page_try WHERE id = ANY (ARRAY(
              SELECT id FROM core.page_try WHERE made_at <= ? LIMIT ?))\
            """)) {
      setTime(change, 1, now.minus(DAY));
      change.setInt(2, MOST_AT_ONCE);
      return change.executeUpdate();
    }
  }

  private static void hold(Connection connection, String what, byte[] hash) throws SQLException {
    LinkTries.holdText(
        connection, "filesacross page " + what + " " + HexFormat.of().formatHex(hash));
  }

  private static void setHashes(PreparedStatement statement, int place, List<byte[]> hashes)
      throws SQLException {
    statement.setArray(
        place, statement.getConnection().createArrayOf("bytea", hashes.toArray(byte[][]::new)));
  }

  private static void setTime(PreparedStatement statement, int place, Instant time)
      throws SQLException {
    statement.setObject(place, time.atOffset(ZoneOffset.UTC));
  }
}
