package com.filesacross.transfers.requests;

import com.filesacross.core.history.Actor;
import com.filesacross.core.settings.OpenWork;
import com.filesacross.core.settings.Setting;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;

/** The Requests whose deadline a person can change with a setting. */
@ApplicationScoped
public class OpenRequests implements OpenWork {

  private final RequestLifecycle lifecycle;

  public OpenRequests(RequestLifecycle lifecycle) {
    this.lifecycle = lifecycle;
  }

  @Override
  public int count(Connection connection, Setting setting) throws SQLException {
    return lifecycle.countOpen(connection, setting);
  }

  @Override
  public Part apply(Connection connection, Actor actor, Setting setting, int value)
      throws SQLException {
    return lifecycle.changeDeadlines(connection, actor, setting, value);
  }
}
