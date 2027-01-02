package com.filesacross.transfers.requests;

import com.filesacross.core.access.AccessCodes;
import com.filesacross.core.access.AccessCodes.Hashed;
import com.filesacross.core.access.LinkTries;
import com.filesacross.core.access.LinkVisitor;
import com.filesacross.core.access.LinkVisits;
import com.filesacross.core.access.ReferenceTries;
import com.filesacross.core.access.ReferenceTries.Counted;
import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.access.UploadLinks.Link;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.RunningTries;
import com.filesacross.core.signin.SecretToken;
import com.filesacross.transfers.requests.RequestLinks.Browser;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.jboss.logging.Logger;

/**
 * An Old Practice that trusts no link in an email types the Reference instead (AD-12). Until the
 * right code, nothing says whether there is such a Request, or what became of it.
 *
 * <p>So the work is the same too: as many transactions, statements and hashes for an invented
 * Reference, which is looked for in a practice that doesn't exist. Nothing waits for a Request, its
 * link or its practice, because somebody can hold them only when they are real. Whatever would take
 * longer for a real one, such as sending a code or locking a link, is left to {@link
 * ReferenceWork}, which finds it in the database by itself. What stays different is that the
 * database reads a few rows more for a real one. With so few tries for each network, nobody can
 * measure that.
 *
 * <p>A Reference belongs in no log, also not that it was looked for in vain.
 */
@ApplicationScoped
public class TypedReferences {

  private static final Logger LOG = Logger.getLogger(TypedReferences.class);

  /** For the log. */
  private static final String WHAT = "Opening a Request with its Reference";

  /**
   * For each Reference as it was typed. The database counts, as in {@link RequestLinks}. Whatever
   * can wait for a Request comes only after this, or its places would be taken only for a real one.
   */
  private static final int TRIES_AT_ONCE = 3;

  private final RunningTries<String> asking = new RunningTries<>(TRIES_AT_ONCE);
  private final RunningTries<String> entering = new RunningTries<>(TRIES_AT_ONCE);

  private final Transactions transactions;
  private final ReferenceTries tries;
  private final LinkTries linkTries;
  private final UploadLinks links;
  private final LinkVisits visits;
  private final AccessCodes codes;
  private final RequestLinks requests;
  private final Clock clock;

  public TypedReferences(
      Transactions transactions,
      ReferenceTries tries,
      LinkTries linkTries,
      UploadLinks links,
      LinkVisits visits,
      AccessCodes codes,
      RequestLinks requests,
      Clock clock) {
    this.transactions = transactions;
    this.tries = tries;
    this.linkTries = linkTries;
    this.links = links;
    this.visits = visits;
    this.codes = codes;
    this.requests = requests;
    this.clock = clock;
  }

  /** What is left to do outside the places for one Reference. */
  private interface Rest extends Supplier<ReferenceAnswer> {}

  private record Pressed(Counted counted, int rememberDays) {}

  /**
   * Somebody pressed for a code. It is only written down, and {@link ReferenceWork} sends it.
   *
   * @param press the ID that the page gave it. Again with the same one, it is the same press
   * @param browser what it holds, or null when it holds nothing for any link. One that has this
   *     Request open or is remembered for it needs no code. This costs more work, but for every
   *     Reference. Whatever fails then, the press is written down, and the code is sent
   */
  public ReferenceAnswer ask(String typed, UUID press, Browser browser, LinkVisitor visitor) {
    var read = References.read(typed);
    if (read.isEmpty()) {
      return new ReferenceAnswer.NotAReference();
    }
    var reference = read.get();
    Rest rest =
        asking.run(
            reference,
            () -> {
              var pressed =
                  run(
                      PracticeScope.NONE,
                      connection ->
                          new Pressed(
                              tries.press(connection, reference, press, browser == null, visitor),
                              Math.toIntExact(
                                  SettingValues.time(connection, Setting.REMEMBERED_BROWSER)
                                      .toDays())));
              var asked = new ReferenceAnswer.Asked(pressed.rememberDays());
              return switch (pressed.counted()) {
                case Counted.Blocked(var until) -> () -> new ReferenceAnswer.Blocked(until);
                case Counted.PressLimit(var nextAt) -> () -> new ReferenceAnswer.PressLimit(nextAt);
                case Counted.Again() -> () -> asked;
                case Counted.Taken() -> ReferenceAnswer.NoPress::new;
                case Counted.Yes _ ->
                    browser == null
                        ? () -> asked
                        : openWithoutCode(reference, press, browser, asked);
              };
            });
    return rest.get();
  }

  /** After the press was counted, or somebody with invented cookies could look without end. */
  private Rest openWithoutCode(
      String reference, UUID press, Browser browser, ReferenceAnswer asked) {
    var found = find(reference);
    var known =
        run(
            found.scope(),
            connection -> {
              var link = currentOf(connection, found);
              return visits.isKnown(
                      connection,
                      link.id(),
                      orMadeUp(browser.visit(link.id())),
                      orMadeUp(browser.remembered(link.id())))
                  ? link.id()
                  : null;
            });
    if (known == null) {
      settle(press, false);
      return () -> asked;
    }
    // Whoever has the secret of a link knows that there is one.
    return () -> {
      if (requests.resume(known, true, browser) instanceof LinkAnswer.Shown shown
          && isOpen(shown)) {
        settle(press, true);
        return new ReferenceAnswer.Opened(shown);
      }
      settle(press, false);
      return asked;
    };
  }

  /**
   * Either no code is needed, or the job may send one now. When this fails, the job sends it by
   * itself a little later, so what the visitor hears stays true.
   */
  private void settle(UUID press, boolean isOpen) {
    try {
      run(
          PracticeScope.NONE,
          connection -> {
            if (isOpen) {
              ReferenceTries.takeBack(connection, press);
            } else {
              tries.release(connection, press);
            }
            return null;
          });
    } catch (RuntimeException e) {
      LOG.errorf("%s failed after a press: %s", WHAT, ErrorSummary.of(e));
    }
  }

  /** So that the same questions are asked whether the browser holds something or not. */
  private static String orMadeUp(String token) {
    return token == null ? SecretToken.next() : token;
  }

  /**
   * @param grant that the codes belong to
   * @param isShut whether no code opens it now: there were too many wrong ones, or it is on hold.
   *     Then the right one isn't used up either, and works again when the hold is over
   */
  private record Expected(UUID grant, List<Hashed> codes, boolean isShut) {}

  /**
   * The code from the email. Every try is saved before it is compared. A code that was used, or
   * that belongs to a Request that can't be opened any more, is a wrong one here.
   *
   * @param isRemembered whether this browser shall need no code next time
   */
  public ReferenceAnswer enter(
      String typed, String code, boolean isRemembered, Browser browser, LinkVisitor visitor) {
    var read = References.read(typed);
    if (read.isEmpty()) {
      return new ReferenceAnswer.NotAReference();
    }
    var digits = AccessCodes.digitsIn(code);
    if (digits.isEmpty()) {
      return new ReferenceAnswer.NotACode();
    }
    var reference = read.get();
    Rest rest =
        entering.run(
            reference,
            () ->
                switch (run(PracticeScope.NONE, c -> tries.code(c, reference, visitor))) {
                  case Counted.Yes counted -> {
                    ReferenceAnswer wrong =
                        counted.left() == 0
                            ? new ReferenceAnswer.Blocked(counted.until())
                            : new ReferenceAnswer.WrongCode(counted.left());
                    yield compare(reference, digits.get(), counted.id())
                        .<Rest>map(right ->
                            () ->
                                open(
                                        right,
                                        reference,
                                        isRemembered,
                                        browser,
                                        counted.compareBy(),
                                        visitor)
                                    .orElse(wrong))
                        .orElse(() -> wrong);
                  }
                  case Counted.Blocked(var until) -> () -> new ReferenceAnswer.Blocked(until);
                  case Counted.PressLimit _, Counted.Again _, Counted.Taken _ ->
                      throw new IllegalStateException("A code is no press");
                });
    return rest.get();
  }

  /**
   * @param grant that the code belongs to
   */
  private record Right(PracticeScope scope, UUID grant, Hashed code) {}

  /** Nothing when it isn't right, whatever the reason is. */
  private Optional<Right> compare(String reference, String digits, UUID counted) {
    var found = find(reference);
    // Nothing here is held, so nobody can make this wait.
    var expected =
        run(
            found.scope(),
            connection -> {
              var link = currentOf(connection, found);
              var open = codes.open(connection, link.id());
              // The lock itself comes later, from the job. D-77: see RequestLinks.byReference.
              var areTooMany =
                  linkTries.areTooMany(
                      connection,
                      link,
                      linkTries.byReference(connection, link, reference, false, counted));
              // Asked for every Reference and before the comparison, so that the right code takes
              // the same way as a wrong one during a hold.
              var isOnHold = RequestRows.isOnHold(connection, found.request(), clock.instant());
              return new Expected(link.id(), open, areTooMany || isOnHold);
            });
    var right = codes.rightOneByReference(expected.codes(), digits);
    return expected.isShut()
        ? Optional.empty()
        : right.map(code -> new Right(found.scope(), expected.grant(), code));
  }

  /** This can wait for the Request, which only whoever has the right code can notice. */
  private Optional<ReferenceAnswer> open(
      Right right,
      String reference,
      boolean isRemembered,
      Browser browser,
      Instant compareBy,
      LinkVisitor visitor) {
    var answer =
        requests.openWith(
            right.scope(),
            right.grant(),
            right.code(),
            isRemembered,
            browser,
            compareBy,
            (connection, opened) -> {
              if (isOpen(opened)) {
                ReferenceTries.takeBack(connection, reference, visitor);
              }
            });
    return isOpen(answer)
        ? Optional.of(new ReferenceAnswer.Opened((LinkAnswer.Shown) answer))
        : Optional.empty();
  }

  private static boolean isOpen(LinkAnswer answer) {
    return answer instanceof LinkAnswer.Shown shown && shown.visit() != null;
  }

  /** The Request, or one that doesn't exist, in a practice that doesn't exist either. */
  private References.Found find(String reference) {
    return run(PracticeScope.NONE, connection -> References.find(connection, reference))
        .orElseGet(
            () -> new References.Found(UUID.randomUUID(), PracticeScope.of(UUID.randomUUID())));
  }

  /** The same for its link. */
  private Link currentOf(Connection connection, References.Found found) throws SQLException {
    return links
        .current(connection, found.request())
        .orElseGet(() ->
            new Link(
                UUID.randomUUID(),
                found.request(),
                true,
                true,
                Instant.EPOCH,
                Duration.ZERO,
                Instant.EPOCH,
                null,
                null,
                0,
                null,
                0,
                false));
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, WHAT, work);
  }
}
