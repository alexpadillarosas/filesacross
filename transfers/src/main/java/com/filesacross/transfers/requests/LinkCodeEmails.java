package com.filesacross.transfers.requests;

import com.filesacross.core.access.AccessCodes;
import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Template;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

/**
 * The email that brings an Old Practice the code for its link. It leaves only while the link works,
 * and only to the address that the link went to.
 */
@ApplicationScoped
public class LinkCodeEmails implements ModuleEmails {

  private final UploadLinks links;
  private final AccessCodes codes;
  private final Gate gate;
  private final History history;
  private final Clock clock;

  public LinkCodeEmails(
      UploadLinks links, AccessCodes codes, Gate gate, History history, Clock clock) {
    this.links = links;
    this.codes = codes;
    this.clock = clock;
    this.gate = gate;
    this.history = history;
  }

  @Override
  public boolean isFor(Template template) {
    return template == Template.UPLOAD_CODE;
  }

  @Override
  public Validity validity(Connection connection, Sent email, String recipient)
      throws SQLException {
    var link = links.find(connection, email.grant());
    // A suspension ended the code, and the practice can go on by now.
    return link.isPresent()
            && codes.isOpen(connection, email.code())
            && recipient.equals(
                LinkConditions.of(connection, gate, link.get(), clock.instant()).address())
        ? Validity.YES
        : Validity.NO;
  }

  /**
   * The code ends, so the page of the link stops saying that it was sent, and whoever waits for it
   * can ask for another one at once. Staff see it, once a day at most. When something ended the
   * code or the link before, the History says that already.
   */
  @Override
  public void neverLeft(Connection connection, Sent email) throws SQLException {
    var link = links.find(connection, email.grant());
    if (!AccessCodes.forget(connection, email.code())
        || link.isEmpty()
        || !LinkConditions.of(connection, gate, link.get(), clock.instant()).works()) {
      return;
    }
    var event = HistoryEvent.LINK_CODE_NEVER_LEFT;
    var isNews =
        History.nthLast(connection, email.subject(), List.of(event), 1)
            .filter(last -> last.isAfter(clock.instant().minus(Duration.ofDays(1))))
            .isEmpty();
    if (isNews) {
      history.record(connection, event, Actor.JOB, email.subject());
    }
  }

  /**
   * Staff see it, once for each kind. It stops no address: anybody with the link can have codes
   * sent, so that isn't enough to stop every practice from sending there.
   */
  @Override
  public void reported(
      Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind)
      throws SQLException {
    var event =
        switch (kind) {
          case DELAYED, DELIVERED -> null;
          case NOT_TRIED -> HistoryEvent.LINK_CODE_NEVER_LEFT;
          case RETURNED, NO_MAILBOX -> HistoryEvent.LINK_CODE_CAME_BACK;
          case COMPLAINT -> HistoryEvent.LINK_CODE_MARKED_AS_SPAM;
        };
    if (event != null
        && History.nthLast(connection, email.subject(), List.of(event), 1).isEmpty()) {
      history.record(connection, event, Actor.JOB, email.subject());
    }
  }
}
