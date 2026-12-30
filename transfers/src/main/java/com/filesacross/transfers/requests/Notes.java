package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.names.TypedText;
import com.filesacross.core.outside.OutsideEntry;
import com.filesacross.core.outside.OutsideLog;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

/**
 * Notes of the people of a practice on a Request (FR-6), whatever its status is. Nobody can change
 * one, and only a Practice Admin deletes one. {@link Requests} shows them.
 *
 * <p>Whoever adds or deletes one holds the practice and then the Request, so the same press counts
 * once and the limit is exact.
 */
@ApplicationScoped
public class Notes {

  /** The same as in the database. */
  public static final int LONGEST = 2000;

  /**
   * Longer than any typed text that could still fit once it is tidy. Tidying makes an object of
   * each line, so a few very long texts at once could take all the memory of the server.
   */
  private static final int LONGEST_TYPED = 10 * LONGEST;

  /** In one part. */
  static final int MOST = 20;

  /** For the log. */
  private static final String WHAT = "A note on a Request";

  /**
   * The last 24 hours, as for every other limit of a day. So no change of the clocks can touch it.
   */
  private static final Duration DAY = Duration.ofDays(1);

  private final Transactions transactions;
  private final History history;
  private final OutsideLog log;
  private final Clock clock;

  public Notes(Transactions transactions, History history, OutsideLog log, Clock clock) {
    this.transactions = transactions;
    this.history = history;
    this.log = log;
    this.clock = clock;
  }

  /**
   * Counts once, however often it comes.
   *
   * @param typed or null. When it is refused, it is written nowhere
   * @param press made by the page before its first try, and the same with each repeat
   */
  public NoteResult add(PracticeScope scope, SignedIn who, UUID request, String typed, UUID press) {
    if (typed != null && typed.length() > LONGEST_TYPED) {
      return new NoteResult.TooLong();
    }
    var text = TypedText.clean(typed);
    if (text.isEmpty()) {
      return new NoteResult.Missing();
    }
    if (text.codePointCount(0, text.length()) > LONGEST) {
      return new NoteResult.TooLong();
    }
    return onRequest(
        scope,
        who,
        Action.ADD_NOTE,
        request,
        connection -> {
          var before = NoteRows.ofPress(connection, request, press);
          if (before.isPresent()) {
            return before.get().equals(new NoteRows.Pressed(who.person(), text))
                ? new NoteResult.Done()
                : new NoteResult.OtherPress();
          }
          if (NoteRows.wasDeleted(connection, request, press)) {
            return new NoteResult.DeletedMeanwhile();
          }
          var now = clock.instant();
          var most = SettingValues.count(connection, Setting.NOTES_PER_DAY);
          var next =
              NoteRows.nthLast(connection, request, most)
                  .map(last -> last.plus(DAY))
                  .filter(now::isBefore);
          if (next.isPresent()) {
            return new NoteResult.Limit(next.get());
          }
          NoteRows.add(connection, Ids.next(now), request, text, who.person(), press, now);
          return new NoteResult.Done();
        });
  }

  /**
   * Its text is nowhere afterwards. The History says that one was deleted, by whom and when. The
   * log outside the database gets its ID, so that a restored backup doesn't bring it back.
   */
  public NoteResult delete(PracticeScope scope, SignedIn who, UUID request, UUID note) {
    return onRequest(
        scope,
        who,
        Action.DELETE_NOTE,
        request,
        connection -> {
          if (NoteRows.isDeleted(connection, request, note)) {
            // Again, because the answer was lost, or a colleague did it.
            return new NoteResult.Done();
          }
          if (!NoteRows.delete(connection, request, note, who.person(), clock.instant())) {
            return new NoteResult.NotFound();
          }
          history.record(
              connection, HistoryEvent.NOTE_DELETED, Actor.person(who.person()), request);
          log.add(connection, OutsideEntry.Kind.NOTE_DELETED, note);
          return new NoteResult.Done();
        });
  }

  private NoteResult onRequest(
      PracticeScope scope,
      SignedIn who,
      Action action,
      UUID request,
      Transactions.Work<NoteResult> work) {
    return LimitedTime.run(
        transactions,
        scope,
        WHAT,
        connection -> {
          PracticeLock.hold(connection, clock, who, action);
          var found = RequestRows.hold(connection, request);
          // The time of the session can have ended in the wait.
          PracticeLock.check(connection, clock, who, action);
          return found.isEmpty() ? new NoteResult.NotFound() : work.run(connection);
        });
  }

  /** The newest ones, for the page of the Request. */
  static NotesPart newest(Connection connection, UUID request) throws SQLException {
    return NoteRows.part(connection, request, null, null, MOST);
  }
}
