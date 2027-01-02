package com.filesacross.core.pages;

import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Template;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.ZoneOffset;

/**
 * The email that brings a code for the form on a public page. It leaves only while somebody can
 * still type that code there, so not after the page was switched off.
 */
@ApplicationScoped
public class PageCodeEmails implements ModuleEmails {

  private final PublicPagesSwitch pagesSwitch;
  private final Clock clock;

  public PageCodeEmails(PublicPagesSwitch pagesSwitch, Clock clock) {
    this.pagesSwitch = pagesSwitch;
    this.clock = clock;
  }

  @Override
  public boolean isFor(Template template) {
    return template == Template.PAGE_CODE;
  }

  @Override
  public Validity validity(Connection connection, Sent email, String recipient)
      throws SQLException {
    if (!pagesSwitch.isOpen()) {
      return Validity.NO;
    }
    try (var question =
        connection.prepareStatement(
            """
            SELECT FROM core.page_code WHERE id = ? AND ended_at IS NULL AND ends_at > ?
              AND EXISTS (SELECT FROM core.public_page WHERE is_on)\
            """)) {
      question.setObject(1, email.subject());
      question.setObject(2, clock.instant().atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        return answer.next() ? Validity.YES : Validity.NO;
      }
    }
  }

  /** The page says what to do when no code arrives. Its own clean-up removes the code. */
  @Override
  public void neverLeft(Connection connection, Sent email) {
    // Nothing to do.
  }

  /** Nobody is told, because a stranger typed the address. */
  @Override
  public void reported(
      Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind) {
    // Nothing to do.
  }
}
