package com.filesacross.server.testing;

import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * The emails that only tell a private person what became of a Request (Story 5.9). The outbox says
 * which ones they are, never their words, so that nothing else can be taken for one.
 */
@ApplicationScoped
public class PersonEmails {

  /** Until the worker looks again at one that had to wait. */
  public static final Duration LOOK_AGAIN = Duration.ofMinutes(15);

  private final SignInHelper helper;
  private final EmailWorker emails;
  private final Clock clock;
  private boolean isStaying;

  PersonEmails(SignInHelper helper, EmailWorker emails, Clock clock) {
    this.helper = helper;
    this.emails = emails;
    this.clock = clock;
  }

  private Set<String> ids() {
    return Set.copyOf(
        helper.asAdministrator(
            """
            SELECT message_id FROM core.email
            WHERE template LIKE 'PERSON\\_%' AND message_id IS NOT NULL\
            """));
  }

  /** Those of the recorded ones. */
  public List<Email> left() {
    return SentEmails.only(ids()::contains);
  }

  /**
   * The recorded ones without them, for whoever looks for a link or a code. Never for a count: one
   * too many would be hidden.
   */
  public List<Email> others() {
    var ids = ids();
    return SentEmails.only(id -> !ids.contains(id));
  }

  /**
   * From now on they stay until the test lets them leave. Say {@link #leaveWithOthers} after it.
   */
  public void stay() {
    isStaying = true;
  }

  public void leaveWithOthers() {
    isStaying = false;
  }

  /**
   * Every email that is due leaves. Those to people do so too and are no recorded emails
   * afterwards, for a test that isn't about them. Otherwise one waits up to 15 minutes for the
   * email with its Request, and leaves beside something else.
   */
  public void sendOthers() {
    // Later than the others, so that it is never by chance which one is looked at first.
    lookAt(clock.instant().plus(LOOK_AGAIN));
    emails.sendDue();
    if (!isStaying) {
      lookAt(clock.instant());
      emails.sendDue();
      SentEmails.remove(ids()::contains);
    }
  }

  private void lookAt(Instant moment) {
    helper.asAdministrator(
        "UPDATE core.email SET due_at = '%s' WHERE template LIKE 'PERSON\\_%%' AND state = 'WAITING'"
            .formatted(moment));
  }
}
