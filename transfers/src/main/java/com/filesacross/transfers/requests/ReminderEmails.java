package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.details.AustralianState;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.Optional;
import java.util.UUID;

/**
 * The email that reminds an Old Practice of a Request, with the link that it has already. As the
 * one that brought the Request, it never says whom that is about (Q-12). It leaves on the morning
 * for which it was made, or never.
 */
@ApplicationScoped
public class ReminderEmails implements ModuleEmails {

  private static final String MORE_TIME = RequestEmails.WORDS.line("so-far.more-time");

  /**
   * How it stands, for what the Old Practice was asked for last.
   *
   * @param returned its files came back. Neither why nor how many, as in every email about files
   * @param takenBack it took them back itself. The page says nothing about that
   */
  private record SoFar(
      String notOpened, String opened, String asked, String returned, String takenBack) {

    /**
     * @param kind as the words call it, with its point, or nothing for the Record itself
     */
    private static SoFar of(String kind) {
      var words = RequestEmails.WORDS;
      var start = "so-far." + kind;
      return new SoFar(
          words.line(start + "sent"),
          words.line(start + "opened"),
          words.line(start + "asked"),
          words.line(start + "returned"),
          words.line(start + "taken-back"));
    }

    private String line(boolean wasOpened, boolean isAsked, ReturnedWhy why) {
      if (why != null) {
        return why.isBySender() ? takenBack : returned;
      }
      if (isAsked) {
        return asked;
      }
      return wasOpened ? opened : notOpened;
    }
  }

  private static final SoFar FIRST = SoFar.of("");
  private static final SoFar MORE = SoFar.of("more-");
  private static final SoFar REPLACE = SoFar.of("replace-");

  private final Outbox outbox;
  private final UploadLinks links;
  private final RequestEmails first;
  private final History history;
  private final Gate gate;
  private final Clock clock;

  public ReminderEmails(
      Outbox outbox,
      UploadLinks links,
      RequestEmails first,
      History history,
      Gate gate,
      Clock clock) {
    this.outbox = outbox;
    this.links = links;
    this.first = first;
    this.history = history;
    this.gate = gate;
    this.clock = clock;
  }

  /** Everything that it depends on is held, and was asked for this plan. */
  void add(Connection connection, UUID request, ReminderPlan plan) throws SQLException {
    var isAsked = plan.askedOn() != null;
    var one =
        new ReminderRows.Reminder(
            Ids.next(plan.at()),
            request,
            plan.link().id(),
            isAsked ? null : plan.made() + 1,
            plan.wasOpened(),
            plan.at(),
            plan.today(),
            plan.askedOn());
    ReminderRows.add(connection, one);
    var practice = Identities.standing(connection).lastChecked().identity();
    var values = new EnumMap<Field, String>(Field.class);
    values.putAll(
        RequestEmails.values(
            practice.name(),
            practice.phone(),
            plan.reference(),
            plan.isUrgent(),
            RequestEmails.isUsbRefused(connection)));
    // Never who chose the day. Whoever sent files that we don't have hears that first.
    var returned =
        plan.wasOpened() ? DeliveryRows.returned(connection, request).orElse(null) : null;
    var lines =
        switch (FilesAsked.openKind(connection, request).orElse(null)) {
          case MORE -> MORE;
          case REPLACEMENT -> REPLACE;
          case null -> FIRST;
        };
    var soFar = lines.line(plan.wasOpened(), isAsked, returned == null ? null : returned.why());
    values.put(
        Field.SO_FAR,
        ReminderPlans.canChooseDay(connection, plan) ? soFar + " " + MORE_TIME : soFar);
    outbox.addFromPractice(
        connection,
        Outbox.Subject.reminder(one.id()),
        Wordings.letter(connection, Template.REQUEST_REMINDER, values, RequestEmails.WORDS),
        plan.address(),
        new Outbox.FromPractice(
            new EmailSender.Sender(RequestEmails.senderOf(practice.name()), practice.replyInbox()),
            one.grant()),
        plan.times().tooLate(one.madeOn()));
    history.record(connection, HistoryEvent.REMINDER_MADE, Actor.JOB, request, one.which());
  }

  @Override
  public Letter.Words words() {
    return RequestEmails.WORDS;
  }

  @Override
  public String wordsOf(Field field) {
    return field == Field.SO_FAR ? FIRST.notOpened() : RequestEmails.exampleOf(field);
  }

  @Override
  public boolean isFor(Template template) {
    return template == Template.REQUEST_REMINDER;
  }

  /**
   * What stands in the Request and its entry of the Directory now.
   *
   * @param pausedUntil or null, also when that day has come
   * @param chosen the last day that the Old Practice chose, or null
   * @param stillAsked the same while no reminder for it was made
   */
  private record Now(
      Status status,
      String address,
      ReminderTimes times,
      boolean isAboutToLeave,
      LocalDate pausedUntil,
      LocalDate chosen,
      LocalDate stillAsked) {

    /** Whoever pauses or chooses removes what waits, so this only finds what slipped through. */
    private boolean wants(ReminderRows.Reminder one, LocalDate today) {
      return one.askedOn() == null
          ? stillAsked == null && (pausedUntil == null || !pausedUntil.isAfter(today))
          : one.askedOn().equals(chosen);
    }
  }

  /**
   * First of all, whether its morning is over. The outbox adds the time of every hold and every
   * suspension since the link was made to the end of an email, also of those that were over long
   * before. After that, only what was true when it was made, with the same words, may leave. It
   * waits while somebody can still undo another sending, which would end this link. Today that is
   * only possible once the address is another one, and then this link is over already.
   */
  @Override
  public Validity validity(Connection connection, Sent email, String recipient)
      throws SQLException {
    var found = ReminderRows.find(connection, email.subject());
    if (found.isEmpty()) {
      return Validity.NO;
    }
    var one = found.get();
    var request = now(connection, one.request());
    var now = clock.instant();
    if (request.isEmpty() || !now.isBefore(request.get().times().tooLate(one.madeOn()))) {
      return Validity.NO;
    }
    var link = links.find(connection, one.grant());
    var isAsBefore =
        request.get().status() == (one.wasOpened() ? Status.OPENED : Status.SENT)
            && recipient.equals(request.get().address())
            && request.get().wants(one, request.get().times().dayOf(now));
    if (link.isEmpty()
        || !isAsBefore
        || !request.get().times().fits(link.get().until(), one.madeOn())) {
      return Validity.NO;
    }
    return switch (LinkConditions.of(connection, gate, link.get(), now).state()) {
      case WORKS -> request.get().isAboutToLeave() ? Validity.WAIT : Validity.YES;
      case LOCKED, ON_HOLD -> Validity.WAIT;
      case ENDED, STOPPED, EXPIRED, FINISHING, ADDING -> Validity.NO;
    };
  }

  private static Optional<Now> now(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT r.status, r.sent_to, e.state, r.sending_at IS NOT NULL, r.paused_until, r.remind_on,
              %s
            FROM transfers.request r JOIN transfers.directory_entry e ON e.id = r.entry_id
            WHERE r.id = ?\
            """
                .formatted(ReminderRows.STILL_ASKED_ON))) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Now(
                    Known.of(Status.class, answer.getString(1)),
                    answer.getString(2),
                    ReminderTimes.in(
                        AustralianState.valueOf(answer.getString(3)),
                        SettingValues.count(connection, Setting.REMINDER_HOUR)),
                    answer.getBoolean(4),
                    answer.getObject(5, LocalDate.class),
                    answer.getObject(6, LocalDate.class),
                    answer.getObject(7, LocalDate.class)))
            : Optional.empty();
      }
    }
  }

  /** The worker says so of every one that it ends, also after a try that can have arrived. */
  @Override
  public void neverLeft(Connection connection, Sent email) throws SQLException {
    ReminderRows.ended(connection, outbox, history, clock.instant(), email.subject());
  }

  /** As for the email that brought the Request: when it came back, nobody sends there any more. */
  @Override
  public void reported(
      Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind)
      throws SQLException {
    if (kind == EmailReports.Kind.NOT_TRIED) {
      // The service itself says that it sent nothing.
      ReminderRows.neverLeft(connection, history, clock.instant(), email.subject());
      return;
    }
    var one = ReminderRows.find(connection, email.subject());
    if (one.isPresent()) {
      var newest = links.newest(connection, one.get().request());
      first.stop(
          connection,
          one.get().request(),
          one.get().grant(),
          newest.isPresent() && newest.get().id().equals(one.get().grant()),
          one.get(),
          before,
          kind);
    }
  }
}
