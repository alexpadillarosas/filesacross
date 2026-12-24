package com.filesacross.core.signin;

import com.filesacross.core.email.Outbox;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

/** Ends everything that somebody could sign in with. The row stays, for the name in the History. */
public final class RemovedPeople {

  /** How many computers were forgotten, and how many sessions ended. */
  public record Ended(int computers, int sessions) {}

  private RemovedPeople() {}

  /** In the order of {@link Accounts#hold}. Whoever signs in at this moment is refused then. */
  public static Ended remove(Connection connection, UUID person, Instant now) throws SQLException {
    InvitationLinks.deleteAllOf(connection, person);
    Outbox.remove(connection, Outbox.Subject.invitation(person));
    Accounts.hold(connection, person);
    Accounts.remove(connection, person, now);
    var computers = RememberedComputers.deleteAll(connection, person);
    RecoveryCodes.deleteAll(connection, person);
    return new Ended(computers, Sessions.endAll(connection, person));
  }
}
