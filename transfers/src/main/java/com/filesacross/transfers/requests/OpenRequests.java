package com.filesacross.transfers.requests;

import com.filesacross.core.history.Actor;
import com.filesacross.core.practices.WhenSuspended;
import com.filesacross.core.settings.OpenWork;
import com.filesacross.core.settings.Setting;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * The Requests whose deadline a person can change with a setting, and what the Super Admin hears of
 * them before suspending a practice. They stay as they are then, and wait.
 */
@ApplicationScoped
public class OpenRequests implements OpenWork, WhenSuspended {

  private final RequestLifecycle lifecycle;

  public OpenRequests(RequestLifecycle lifecycle) {
    this.lifecycle = lifecycle;
  }

  @Override
  public int count(Connection connection, Setting setting) throws SQLException {
    return lifecycle.countOpen(connection, setting);
  }

  @Override
  public int countOpen(Connection connection) throws SQLException {
    try (var question =
            connection.prepareStatement(
                "SELECT count(*) FROM transfers.request WHERE status NOT IN ('COMPLETE', 'CLOSED')");
        var answer = question.executeQuery()) {
      answer.next();
      return answer.getInt(1);
    }
  }

  @Override
  public Part apply(Connection connection, Actor actor, Setting setting, int value)
      throws SQLException {
    return lifecycle.changeDeadlines(connection, actor, setting, value);
  }
}
