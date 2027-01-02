package com.filesacross.transfers.requests;

import com.filesacross.core.access.Grants.EndReason;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.email.Template;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.RefusedException;
import com.filesacross.core.history.History;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.transfers.requests.SupportView.Email;
import com.filesacross.transfers.requests.SupportView.Entry;
import com.filesacross.transfers.requests.SupportView.File;
import com.filesacross.transfers.requests.SupportView.SupportBy;
import com.filesacross.transfers.requests.SupportView.SupportFileState;
import com.filesacross.transfers.requests.SupportView.SupportRefusal;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The Super Admin finds out why a Request is stuck (FR-31). This only reads, in every practice,
 * with functions of the database that can give nothing else. The one thing that it writes is an
 * entry in the log of the platform for each Request that is opened. No practice sees that.
 */
@ApplicationScoped
public class SupportViews {

  /** Requests in one answer to a search. */
  private static final int FOUND = 50;

  /** Entries of the History of one Request. Hardly any has so many. */
  private static final int ENTRIES = 500;

  /** Emails of one Request, and files. Hardly any has so many. */
  private static final int PARTS = 200;

  /** Openings on one page of the log. */
  private static final int OPENINGS = 100;

  /**
   * @param requests the newest first
   * @param isMoreLeft whether there are older ones
   */
  public record Found(List<SupportRequest> requests, boolean isMoreLeft) {}

  /**
   * After which one a list goes on. Both belong to the last one that was shown.
   *
   * @param madeAt as the list said it
   */
  public record Place(Instant madeAt, UUID request) {}

  /**
   * One Request that was opened.
   *
   * @param by the name of whoever opened it, or the email address of an account without a name
   * @param isByRemoved whether that account isn't there any more
   * @param practice its name as it is now
   * @param reference or null when the Request was deleted since
   */
  public record Opening(
      UUID id, Instant at, String by, boolean isByRemoved, String practice, String reference) {}

  /**
   * @param openings the newest first
   * @param isMoreLeft whether there are older ones
   */
  public record Log(List<Opening> openings, boolean isMoreLeft) {}

  private final Transactions transactions;
  private final History history;
  private final Clock clock;

  public SupportViews(Transactions transactions, History history, Clock clock) {
    this.transactions = transactions;
    this.history = history;
    this.clock = clock;
  }

  /**
   * @param typed what somebody typed as a Reference
   */
  public Found byReference(String typed) {
    return References.read(typed)
        .map(reference -> search(reference, null, null))
        .orElseGet(() -> new Found(List.of(), false));
  }

  /**
   * @param after where to go on, or null for the newest
   */
  public Found ofPractice(UUID practice, Place after) {
    return search(null, practice, after);
  }

  private Found search(String reference, UUID practice, Place after) {
    return LimitedTime.run(
        transactions,
        PracticeScope.PLATFORM,
        "The support view",
        connection -> {
          try (var question =
              connection.prepareStatement(
                  """
                  SELECT found_id, found_reference, found_new_practice, found_old_practice,
                    found_status, found_status_since, found_made_at, found_first_sent_at
                  FROM transfers.support_search(?, ?, ?, ?, ?)\
                  """)) {
            question.setString(1, reference);
            question.setObject(2, practice, Types.OTHER);
            question.setObject(
                3, after == null ? null : at(after.madeAt()), Types.TIMESTAMP_WITH_TIMEZONE);
            question.setObject(4, after == null ? null : after.request(), Types.OTHER);
            question.setInt(5, FOUND + 1);
            var found = new ArrayList<SupportRequest>();
            try (var answer = question.executeQuery()) {
              while (answer.next()) {
                found.add(requestIn(answer));
              }
            }
            return new Found(found.stream().limit(FOUND).toList(), found.size() > FOUND);
          }
        });
  }

  /**
   * The only way to see one. The entry in the log is written first, in the same transaction, and
   * the functions give nothing without it. When anything fails, neither is there.
   *
   * @return nothing when there is no such Request. Then nothing is written either
   * @throws RefusedException when this person isn't the Super Admin any more
   */
  public Optional<SupportView> open(SignedIn superAdmin, UUID request) {
    try {
      return openNow(superAdmin, request);
    } catch (GoneException _) {
      return Optional.empty();
    }
  }

  private Optional<SupportView> openNow(SignedIn superAdmin, UUID request) {
    return LimitedTime.run(
        transactions,
        PracticeScope.PLATFORM,
        "The support view",
        connection -> {
          var practice = practiceOf(connection, request);
          if (practice.isEmpty()) {
            return Optional.empty();
          }
          var entry =
              history.recordSupportOpening(connection, superAdmin.actor(), request, practice.get());
          PracticeLock.check(connection, clock, superAdmin, Action.OPEN_FOR_SUPPORT);
          return Optional.of(read(connection, entry));
        });
  }

  /**
   * The Request was deleted in the moment in which somebody opened it. Then the entry must go, too.
   */
  private static final class GoneException extends RuntimeException {
    private static final long serialVersionUID = 1L;
  }

  private static Optional<UUID> practiceOf(Connection connection, UUID request)
      throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT found_practice_id FROM transfers.support_find(?)")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(answer.getObject(1, UUID.class)) : Optional.empty();
      }
    }
  }

  /** All of it in one statement, so that all of it is of the same moment. */
  private SupportView read(Connection connection, UUID entry) throws SQLException {
    var emails = new ArrayList<Email>();
    var files = new ArrayList<File>();
    var entries = new ArrayList<Entry>();
    // Before the question, so that nothing newer than this is missing.
    var asOf = clock.instant();
    var given = 0;
    var notShown = 0;
    SupportView found = null;
    try (var question =
        connection.prepareStatement(
            """
            SELECT part, r.*, e.*, f.*, h.*
            FROM (VALUES (1, 'REQUEST'), (2, 'EMAIL'), (3, 'FILE'), (4, 'ENTRY')) AS parts (place, part)
              LEFT JOIN transfers.support_request(?, ?) r ON part = 'REQUEST'
              LEFT JOIN transfers.support_emails(?, ?) WITH ORDINALITY
                AS e (template, email_made_at, email_state, email_place) ON part = 'EMAIL'
              LEFT JOIN transfers.support_files(?, ?) WITH ORDINALITY
                AS f (file_round, file_number, file_state, file_since, file_size, file_virus, file_why,
                  file_place) ON part = 'FILE'
              LEFT JOIN transfers.support_history(?, ?) WITH ORDINALITY
                AS h (entry_id, entry_type, entry_at, entry_by, old_status, new_status, reason, old_day,
                  new_day, files, number, round, days, wrong_tries, entry_place) ON part = 'ENTRY'
            ORDER BY place, email_place, file_place, entry_place\
            """)) {
      for (var place = 1; place <= 7; place += 2) {
        question.setObject(place, entry);
      }
      setMoment(question, 2, asOf);
      question.setInt(4, PARTS + 1);
      question.setInt(6, PARTS + 1);
      question.setInt(8, ENTRIES + 1);
      try (var answer = question.executeQuery()) {
        while (answer.next()) {
          switch (answer.getString("part")) {
            case "REQUEST" -> {
              if (answer.getObject("found_id") == null) {
                throw new GoneException();
              }
              found = viewIn(answer);
            }
            case "EMAIL" -> {
              if (answer.getObject("email_place") != null) {
                emails.add(emailIn(answer));
              }
            }
            case "FILE" -> {
              if (answer.getObject("file_place") != null) {
                files.add(fileIn(answer));
              }
            }
            default -> {
              if (answer.getObject("entry_id") != null && ++given <= ENTRIES) {
                var event = Known.of(RequestEvent.class, answer.getString("entry_type"));
                if (event == null) {
                  notShown++;
                } else if (SupportEvent.of(event) != SupportEvent.HIDDEN) {
                  entries.add(entryIn(answer, event));
                }
              }
            }
          }
        }
      }
    }
    return new SupportView(
        asOf,
        found.request(),
        found.patientName(),
        found.dateOfBirth(),
        found.closedReason(),
        found.notSent(),
        found.signBy(),
        found.sendBy(),
        found.deleteAt(),
        found.isSuspended(),
        emails.stream().limit(PARTS).toList(),
        emails.size() > PARTS,
        files.stream().limit(PARTS).toList(),
        files.size() > PARTS,
        List.copyOf(entries),
        given > ENTRIES,
        notShown);
  }

  private static SupportView viewIn(ResultSet answer) throws SQLException {
    var request = requestIn(answer);
    return new SupportView(
        null,
        request,
        answer.getString("found_patient_name"),
        answer.getObject("found_date_of_birth", LocalDate.class),
        Known.of(ClosedReason.class, answer.getString("found_closed_reason")),
        Known.of(NotSent.class, answer.getString("found_not_sent")),
        request.status() == Status.WAITING_FOR_SIGNATURE ? momentIn(answer, "found_sign_by") : null,
        request.status() == Status.READY_TO_SEND ? momentIn(answer, "found_send_by") : null,
        momentIn(answer, "found_delete_at"),
        answer.getBoolean("found_suspended"),
        List.of(),
        false,
        List.of(),
        false,
        List.of(),
        false,
        0);
  }

  static SupportRequest requestIn(ResultSet answer) throws SQLException {
    return new SupportRequest(
        answer.getObject("found_id", UUID.class),
        answer.getString("found_reference"),
        answer.getString("found_new_practice"),
        answer.getString("found_old_practice"),
        Known.of(Status.class, answer.getString("found_status")),
        momentIn(answer, "found_status_since"),
        momentIn(answer, "found_made_at"),
        momentIn(answer, "found_first_sent_at"));
  }

  private static Email emailIn(ResultSet answer) throws SQLException {
    var template = Known.of(Template.class, answer.getString("template"));
    return new Email(
        template == null ? null : SupportEmail.of(template).orElse(null),
        momentIn(answer, "email_made_at"),
        Known.of(EmailState.class, answer.getString("email_state")));
  }

  private static File fileIn(ResultSet answer) throws SQLException {
    var state = Known.of(SupportFileState.class, answer.getString("file_state"));
    return new File(
        answer.getObject("file_round", Integer.class),
        answer.getObject("file_number", Integer.class),
        state == SupportFileState.PASSED && answer.getBoolean("file_virus")
            ? SupportFileState.BLOCKED
            : state,
        momentIn(answer, "file_since"),
        answer.getLong("file_size"),
        Known.of(SupportRefusal.class, answer.getString("file_why")));
  }

  /** What a reason or a number means depends on the kind, as in {@link RequestHistoryEntry}. */
  private static Entry entryIn(ResultSet answer, RequestEvent event) throws SQLException {
    var reason = answer.getString("reason");
    var number = answer.getObject("number", Integer.class);
    return new Entry(
        answer.getObject("entry_id", UUID.class),
        event,
        momentIn(answer, "entry_at"),
        Known.of(SupportBy.class, answer.getString("entry_by")),
        Known.of(Status.class, answer.getString("old_status")),
        Known.of(Status.class, answer.getString("new_status")),
        event == RequestEvent.REQUEST_STATUS_CHANGED ? Known.of(ClosedReason.class, reason) : null,
        event == RequestEvent.SIGNING_ENDED ? Known.of(EndReason.class, reason) : null,
        event == RequestEvent.SENDING_STOPPED ? Known.of(NotSent.class, reason) : null,
        event == RequestEvent.FILES_REFUSED ? Known.of(SupportRefusal.class, reason) : null,
        event == RequestEvent.FILES_RETURNED ? Known.of(ReturnedWhy.class, reason) : null,
        event == RequestEvent.SIGNING_LINK_RETURNED
            ? Known.of(FormEmailProblem.class, reason)
            : null,
        answer.getObject("old_day", LocalDate.class),
        answer.getObject("new_day", LocalDate.class),
        answer.getObject("files", Integer.class),
        event == RequestEvent.FILES_RECEIVED ? number : null,
        isEndOfFiles(event) ? number : null,
        isAboutAReminder(event) ? number : null,
        event == RequestEvent.FILE_DOWNLOADED ? number : null,
        answer.getObject("round", Integer.class),
        answer.getObject("days", Integer.class),
        answer.getObject("wrong_tries", Integer.class));
  }

  private static boolean isEndOfFiles(RequestEvent event) {
    return event == RequestEvent.RECEIVED_FILES_CONFIRMED
        || event == RequestEvent.UNCONFIRMED_FILES_DELETED;
  }

  /** A reminder is an email too, so what came back can have been one. */
  private static boolean isAboutAReminder(RequestEvent event) {
    return event == RequestEvent.REMINDER_MADE
        || event == RequestEvent.REMINDER_NEVER_LEFT
        || event == RequestEvent.REMINDER_UNCLEAR
        || event == RequestEvent.SENT_EMAIL_CAME_BACK
        || event == RequestEvent.SENT_EMAIL_MARKED_AS_SPAM;
  }

  /**
   * @param before the opening after which to go on, or null for the newest
   */
  public Log log(UUID before) {
    return LimitedTime.run(
        transactions,
        PracticeScope.PLATFORM,
        "The support view",
        connection -> {
          try (var question =
              connection.prepareStatement(
                  """
                  SELECT o.found_id, o.found_at, coalesce(p.name, p.email), p.id IS NULL,
                    o.found_practice, o.found_reference
                  FROM transfers.support_openings(?, ?) o LEFT JOIN core.person p ON p.id = o.found_by
                  ORDER BY o.found_at DESC, o.found_id DESC\
                  """)) {
            question.setObject(1, before, Types.OTHER);
            question.setInt(2, OPENINGS + 1);
            var found = new ArrayList<Opening>();
            try (var answer = question.executeQuery()) {
              while (answer.next()) {
                found.add(
                    new Opening(
                        answer.getObject(1, UUID.class),
                        answer.getObject(2, OffsetDateTime.class).toInstant(),
                        answer.getString(3),
                        answer.getBoolean(4),
                        answer.getString(5),
                        answer.getString(6)));
              }
            }
            return new Log(found.stream().limit(OPENINGS).toList(), found.size() > OPENINGS);
          }
        });
  }

  static void setMoment(PreparedStatement question, int place, Instant moment) throws SQLException {
    question.setObject(place, at(moment));
  }

  private static OffsetDateTime at(Instant moment) {
    return moment.atOffset(ZoneOffset.UTC);
  }

  static Instant momentIn(ResultSet answer, String column) throws SQLException {
    var moment = answer.getObject(column, OffsetDateTime.class);
    return moment == null ? null : moment.toInstant();
  }
}
