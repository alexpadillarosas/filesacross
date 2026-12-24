package com.filesacross.core.signin;

import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;

/** What is left of sign-ins and invitations, also in a practice where nobody signs in. */
@ApplicationScoped
public class ExpiredSignIns {

  private final Sessions sessions;

  public ExpiredSignIns(Sessions sessions) {
    this.sessions = sessions;
  }

  /** Every link, session and remembered computer of this practice whose time is over. */
  public void remove(Connection connection, Instant now) throws SQLException {
    InvitationLinks.deleteOld(connection, now);
    RememberedComputers.deleteOld(connection, now);
    sessions.deleteOld(connection, now);
  }
}
