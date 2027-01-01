package com.filesacross.transfers.requests;

import com.filesacross.core.access.Grants;
import com.filesacross.core.access.Grants.Emailed;
import com.filesacross.core.access.Grants.EndReason;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.GrantPurpose;
import com.filesacross.core.gate.RefusedException;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.practices.PracticeStates;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Optional;
import org.jboss.logging.Logger;

/**
 * Opens a form with the link that was emailed, together with the right date of birth. Without one,
 * the link does nothing at all, so that a program which opens every link in an email changes
 * nothing. Whoever has the right date gets the same form as with a code, and everything after that
 * is in {@link SigningForms}.
 *
 * <p>The email may have gone to a stranger. So nobody who gives a wrong date ever waits for the
 * practice, or makes others wait for it: only the row of the link is held then.
 */
@ApplicationScoped
public class EmailedForms {

  private static final Logger LOG = Logger.getLogger(EmailedForms.class);

  private final Transactions transactions;
  private final Grants grants;
  private final Gate gate;
  private final SigningForms forms;
  private final Clock clock;

  public EmailedForms(
      Transactions transactions, Grants grants, Gate gate, SigningForms forms, Clock clock) {
    this.transactions = transactions;
    this.grants = grants;
    this.gate = gate;
    this.forms = forms;
    this.clock = clock;
  }

  /**
   * @param token what the link says
   * @param typed the date of birth, in every way that Staff can type it too
   * @param earlier the token of the session that the browser has, or null. It ends when this opens
   * @throws RefusedException when the practice can't go on now, but perhaps later
   */
  public EmailedAnswer open(String token, String typed, String earlier) {
    var answer =
        grants
            .scopeOfCode(token)
            .map(scope -> open(scope, token, TypedDate.of(typed)))
            .orElseGet(EmailedAnswer.Over::new);
    if (answer instanceof EmailedAnswer.Opened) {
      // Its own session before this one has ended already, so this is about another form.
      grants.leave(earlier, null, EndReason.OTHER_CODE);
    }
    return answer;
  }

  private EmailedAnswer open(PracticeScope scope, String token, Optional<LocalDate> date) {
    // Counted before it is compared, and by itself, so that many at once are not one.
    var counted = run(scope, connection -> count(connection, token, date));
    if (counted.refusal() != null) {
      return counted.refusal();
    }
    var wrong =
        run(
            scope,
            connection ->
                isRight(connection, counted.link(), date.get())
                    ? null
                    : wrong(connection, counted));
    if (wrong != null) {
      return wrong;
    }
    EmailedAnswer answer;
    try {
      answer = run(scope, connection -> openHeld(connection, token, counted, date.get()));
    } catch (RuntimeException e) {
      giveTryBack(scope, counted.link());
      throw e;
    }
    if (answer instanceof EmailedAnswer.Over) {
      giveTryBack(scope, counted.link());
    }
    return answer;
  }

  /** A right date costs nothing. When that can't be saved either, it stays counted. */
  private void giveTryBack(PracticeScope scope, Emailed link) {
    try {
      run(
          scope,
          connection -> {
            Grants.giveTryBack(connection, link);
            return null;
          });
    } catch (RuntimeException e) {
      LOG.warnf("A try for an emailed form stays counted: %s", ErrorSummary.of(e));
    }
  }

  /**
   * @param refusal why nothing is compared, or null
   * @param isLast whether nothing works any more unless this date is right
   */
  private record Counted(Emailed link, boolean isLast, EmailedAnswer refusal) {

    private static Counted not(EmailedAnswer refusal) {
      return new Counted(null, false, refusal);
    }
  }

  private Counted count(Connection connection, String token, Optional<LocalDate> date)
      throws SQLException {
    var link = grants.emailed(connection, token);
    var refusal = refusalOf(connection, link);
    if (refusal.isPresent()) {
      return Counted.not(refusal.get());
    }
    // Only now, so that a link that opens nothing says the same whatever is typed.
    if (date.isEmpty()) {
      return Counted.not(new EmailedAnswer.NotADate());
    }
    var tried = grants.countTry(connection, link.get());
    if (tried.isEmpty()) {
      // Too many, unless it ended for another reason since then.
      grants.lock(connection, link.get());
      return Counted.not(ended(grants.emailed(connection, token)));
    }
    return new Counted(link.get(), tried.get().isLast(), null);
  }

  /** Whether it opens nothing now, whatever the date is. */
  private Optional<EmailedAnswer> refusalOf(Connection connection, Optional<Emailed> found)
      throws SQLException {
    // A code on a screen has a token of the same kind, and is no link.
    if (found.isEmpty() || found.get().reason() != null) {
      return Optional.of(ended(found));
    }
    var link = found.get();
    if (FormLinkTime.of(connection, link.grant(), clock.instant()).isOver(clock.instant())
        || !SigningForms.isWaiting(PackRows.read(connection, link.subject()))) {
      return Optional.of(new EmailedAnswer.Over());
    }
    var visitor =
        new Caller.GrantHolder(
            link.grant(), GrantPurpose.SIGN_BY_EMAIL, PracticeStates.current(connection), false);
    var decision = gate.decide(visitor, Action.GO_ON_SIGNING);
    if (decision != Decision.ALLOWED) {
      throw new RefusedException(decision);
    }
    return Optional.empty();
  }

  private static EmailedAnswer ended(Optional<Emailed> link) {
    return link.isPresent() && link.get().reason() == EndReason.WRONG_ANSWERS
        ? new EmailedAnswer.Locked()
        : new EmailedAnswer.Over();
  }

  private static boolean isRight(Connection connection, Emailed link, LocalDate date)
      throws SQLException {
    return isRight(PackRows.read(connection, link.subject()), date);
  }

  private static boolean isRight(Optional<SigningPack> pack, LocalDate date) {
    return pack.isPresent() && pack.get().patient().dateOfBirth().equals(date);
  }

  private EmailedAnswer wrong(Connection connection, Counted counted) throws SQLException {
    if (!counted.isLast()) {
      return new EmailedAnswer.WrongDate();
    }
    grants.lock(connection, counted.link());
    return new EmailedAnswer.Locked();
  }

  /**
   * Whoever gets here knew the date a moment ago. Now everything is held, as always when something
   * is shown, and asked again.
   */
  private EmailedAnswer openHeld(
      Connection connection, String token, Counted counted, LocalDate date) throws SQLException {
    PracticeLock.hold(connection);
    var pack = SigningForms.held(connection, counted.link().subject());
    var link = grants.holdEmailed(connection, token);
    var refusal = refusalOf(connection, link);
    if (refusal.isPresent()) {
      return refusal.get();
    }
    if (!isRight(pack, date)) {
      return wrong(connection, counted);
    }
    var session = grants.openEmailed(connection, link.get());
    var held = grants.held(connection, session).orElseThrow();
    return new EmailedAnswer.Opened(
        session, held.opening(), forms.shown(connection, held, pack.get()));
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, "A form from an email", work);
  }
}
