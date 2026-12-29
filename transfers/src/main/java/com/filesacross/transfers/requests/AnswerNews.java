package com.filesacross.transfers.requests;

import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Template;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * The news of an answer, which calls Staff to a Request. Before each try it is asked whether the
 * Request still waits for them, because it can have gone on or ended while a worker had the email.
 */
@ApplicationScoped
public class AnswerNews implements ModuleEmails {

  @Override
  public boolean isFor(Template template) {
    return template == Template.REQUEST_ANSWERED;
  }

  /** Only of the newest answer, as long as the status is still the one that came with it. */
  @Override
  public Validity validity(Connection connection, Sent email, String recipient)
      throws SQLException {
    return AnswerRows.isWaitedFor(connection, email.subject()) ? Validity.YES : Validity.NO;
  }

  /** The page of the Request shows the answer itself. */
  @Override
  public void neverLeft(Connection connection, Sent email) {}

  @Override
  public void reported(
      Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind) {}
}
