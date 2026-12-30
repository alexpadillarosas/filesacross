package com.filesacross.transfers.directory;

import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.transfers.directory.ChangeRows.Row;
import com.filesacross.transfers.directory.ChangeRows.Stored;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The emails about a proposal to replace an address: one reminder that it waits, and one to the old
 * address once it is replaced. Nothing ever goes to the new address (Q-49), and nobody hears of a
 * proposal that ended without an effect, or of a reversal.
 */
@ApplicationScoped
public class ChangeEmails implements ModuleEmails {

  private static final Letter.Words WORDS =
      Letter.Words.beside(ChangeEmails.class, "change-email.en-AU.properties");

  /** Later, it is no news any more. */
  private static final Duration LONGEST_WAIT = Duration.ofDays(7);

  private final Outbox outbox;
  private final Clock clock;

  public ChangeEmails(Outbox outbox, Clock clock) {
    this.outbox = outbox;
    this.clock = clock;
  }

  /**
   * To the Super Admin, who can always decide, and to the practice while a second person of it can.
   * They say neither which addresses nor whose they are.
   */
  void remind(Connection connection, Row change, boolean canPracticeDecide) throws SQLException {
    if (canPracticeDecide) {
      outbox.addWithoutAddress(
          connection,
          Subject.waitingChange(change.id()),
          Wordings.letter(connection, Template.CHANGE_WAITS, Map.of(), WORDS),
          change.decideBy());
    }
    outbox.addWithoutAddress(
        connection,
        Subject.changeForSuperAdmin(change.id()),
        Wordings.letter(connection, Template.CHANGE_WAITS_FOR_SUPER_ADMIN, Map.of(), WORDS),
        change.decideBy());
  }

  /**
   * @param all or only that of the practice, because the Super Admin must still decide
   */
  void stopReminding(Connection connection, UUID change, boolean all) throws SQLException {
    outbox.removeWaiting(connection, Subject.waitingChange(change));
    if (all) {
      outbox.removeWaiting(connection, Subject.changeForSuperAdmin(change));
    }
  }

  /**
   * The only place where the old address hears of anything, and only once it was replaced. Whether
   * it should hear of the proposal already is D-82, open. It never says which address is the new
   * one, or which practice wanted that.
   */
  void tellOldAddress(Connection connection, Row change) throws SQLException {
    var entry = DirectoryRows.withIds(connection, List.of(change.entry())).get(change.entry());
    outbox.addFromUs(
        connection,
        Subject.replacedAddress(change.id()),
        Wordings.letter(
            connection,
            Template.ADDRESS_REPLACED,
            Map.of(Field.BUSINESS_NAME, entry.name()),
            WORDS),
        change.oldEmail(),
        clock.instant().plus(LONGEST_WAIT));
  }

  /** It is the right one again. */
  void forgetOldAddress(Connection connection, UUID change) throws SQLException {
    outbox.removeWaiting(connection, Subject.replacedAddress(change));
  }

  @Override
  public Letter.Words words() {
    return WORDS;
  }

  @Override
  public boolean isFor(Template template) {
    return template == Template.CHANGE_WAITS
        || template == Template.CHANGE_WAITS_FOR_SUPER_ADMIN
        || template == Template.ADDRESS_REPLACED;
  }

  /** A reminder while it waits, and the news about the old address until it is that one again. */
  @Override
  public Validity validity(Connection connection, Sent email, String recipient)
      throws SQLException {
    var found = ChangeRows.withId(connection, email.subject());
    if (found.isEmpty()) {
      return Validity.NO;
    }
    var change = found.get();
    // Only the old address is stored with an email.
    var isRight =
        recipient == null
            ? change.isPending(clock.instant())
            : change.state() == Stored.APPROVED && !change.isReversed();
    return isRight ? Validity.YES : Validity.NO;
  }

  /** Nobody can do anything about it. */
  @Override
  public void neverLeft(Connection connection, Sent email) {}

  /** It stops no address: a reversal can bring it back, and then it must be as it was. */
  @Override
  public void reported(
      Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind) {}
}
