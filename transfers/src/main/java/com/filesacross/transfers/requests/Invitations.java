package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.ModuleEmails.Validity;
import com.filesacross.core.invitations.InvitationAnswers;
import com.filesacross.core.invitations.InvitationAnswers.Wording;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.transfers.directory.Addresses;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Keeps that somebody of an Old Practice wants to hear of FilesAcross, after the practice got the
 * files (D-26, open). The address is the one that the Request went to, and nobody can give another
 * one.
 */
@ApplicationScoped
public class Invitations {

  /** For the log. */
  private static final String WHAT = "The answer to the invitation";

  private final Transactions transactions;
  private final ReleaseNews news;
  private final Clock clock;

  public Invitations(Transactions transactions, ReleaseNews news, Clock clock) {
    this.transactions = transactions;
    this.news = news;
    this.clock = clock;
  }

  /**
   * @param visiting the token of the browser for this link, or null
   * @return false for everybody who doesn't hear of the release either, and when the address isn't
   *     usable any more, for example because somebody wants to replace it
   */
  public boolean sayYes(UUID grant, String visiting, Wording wording) {
    return visiting != null
        && UploadLinks.scopeOf(transactions, grant)
            .map(scope ->
                LimitedTime.run(
                    transactions,
                    scope,
                    WHAT,
                    connection -> {
                      // Nobody suspends the practice at the same moment.
                      PracticeLock.hold(connection);
                      var visited = news.visited(connection, grant, visiting);
                      if (visited.isEmpty()
                          || !isUsable(connection, visited.get().request(), clock.instant())) {
                        return false;
                      }
                      InvitationAnswers.keep(
                          connection,
                          visited.get().released().delivery(),
                          wording,
                          RequestRows.sentToOf(connection, visited.get().request()),
                          clock.instant());
                      return true;
                    }))
            .orElse(false);
  }

  /** Whether an email could go there now. */
  private static boolean isUsable(Connection connection, UUID request, Instant now)
      throws SQLException {
    var entry = RequestRows.entryOf(connection, request).orElseThrow();
    Addresses.hold(connection, entry);
    return RequestEmails.stateOf(connection, entry, RequestRows.markOf(connection, request), now)
        == Validity.YES;
  }
}
