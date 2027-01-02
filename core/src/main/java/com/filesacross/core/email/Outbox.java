package com.filesacross.core.email;

import com.filesacross.core.database.ForGood;
import com.filesacross.core.encryption.SecretBox;
import com.filesacross.core.ids.Ids;
import jakarta.enterprise.context.ApplicationScoped;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The only way to send an email (AD-9). It is added in the transaction of the change that it is
 * about, so there is never one without the other. {@link EmailWorker} sends it afterwards.
 */
@ApplicationScoped
public class Outbox {

  /**
   * An encrypted link or code: whatever gives access, and is readable only in the email itself.
   *
   * @param email the ID of the email that it is for. It can be opened only for that one
   */
  public record ClosedSecret(UUID email, byte[] closed) {}

  /** What an email is about. When that ends, the email goes too. */
  public record Subject(Kind kind, UUID id) {

    private enum Kind {
      INVITATION(Template.INVITATION, "invitation_id"),
      ACCESS_CODE(Template.REPLY_INBOX_CODE, "access_code_id"),
      LINK_CODE(Template.UPLOAD_CODE, "access_code_id"),
      CHECKED_DETAILS(Template.PRACTICE_CHANGED, "practice_identity_id"),
      CHANGED_FILE(Template.FILE_CHANGED, "file_id"),
      LATE_FILES(Template.SCANS_LATE, "about_id"),
      ENDING_REQUEST(Template.REQUEST_ENDS_SOON, "about_id"),
      ENDING_LINK(Template.LINK_ENDS_SOON, "about_id"),
      ANSWER(Template.REQUEST_ANSWERED, "about_id"),
      REQUEST(Template.REQUEST, "about_id"),
      REMINDER(Template.REQUEST_REMINDER, "about_id"),
      ENDED_REQUEST(Template.REQUEST_ENDED, "about_id"),
      ARRIVED_REQUEST(Template.REQUEST_ARRIVED, "about_id"),
      FILES_TO_ANSWER(Template.FILES_NEED_ANSWER, "about_id"),
      REFUSED_FILES(Template.FILES_NOT_ACCEPTED, "about_id"),
      DELETED_FILES(Template.FILES_DELETED, "about_id"),
      GONE_FILES(Template.FILES_GONE, "about_id"),
      DELAYED_CHECK(Template.CHECK_DELAYED, "about_id"),
      DELAYED_CHECK_FOR_PRACTICE(Template.CHECK_DELAYED_FOR_PRACTICE, "about_id"),
      SENT_FILES(Template.SENDING_RECEIPT, "about_id"),
      SENT_FILES_INCOMPLETE(Template.SENDING_RECEIPT_INCOMPLETE, "about_id"),
      SUSPENSION(Template.PRACTICE_STILL_SUSPENDED, "about_id"),
      WAITING_CHANGE(Template.CHANGE_WAITS, "about_id"),
      CHANGE_FOR_SUPER_ADMIN(Template.CHANGE_WAITS_FOR_SUPER_ADMIN, "about_id"),
      REPLACED_ADDRESS(Template.ADDRESS_REPLACED, "about_id"),
      SIGN_IN_RESET(Template.SIGN_IN_RESET, "person_id"),
      FORM_TO_SIGN(Template.FORM_TO_SIGN, "about_id"),
      ARRIVED_FILES(Template.RECORD_ARRIVED, "about_id"),
      PAGE_CODE(Template.PAGE_CODE, "about_id"),
      PAGE_FORM_SIGNED(Template.PAGE_FORM_SIGNED, "about_id"),
      CONFIRMED_FILES(Template.DELIVERY_RECEIPT, "about_id"),
      CONFIRMED_FILES_FOR_PRACTICE(Template.DELIVERY_RECEIPT_COPY, "about_id"),
      ENDING_FILES(Template.FILES_DELETED_SOON, "about_id"),
      PERSON_SENT(Template.PERSON_SENT, "about_id"),
      PERSON_ARRIVED(Template.PERSON_ARRIVED, "about_id"),
      PERSON_PROBLEM(Template.PERSON_PROBLEM, "about_id"),
      PERSON_WITHDRAWN(Template.PERSON_WITHDRAWN, "about_id");

      private final Template template;
      private final String column;

      Kind(Template template, String column) {
        this.template = template;
        this.column = column;
      }
    }

    public static Subject invitation(UUID id) {
      return new Subject(Kind.INVITATION, id);
    }

    public static Subject accessCode(UUID id) {
      return new Subject(Kind.ACCESS_CODE, id);
    }

    /** A code for whoever has an Upload Link. */
    public static Subject linkCode(UUID id) {
      return new Subject(Kind.LINK_CODE, id);
    }

    /** Of this person, who gets the link. */
    public static Subject signInReset(UUID person) {
      return new Subject(Kind.SIGN_IN_RESET, person);
    }

    /** The details of a practice as they were checked. */
    public static Subject checkedDetails(UUID id) {
      return new Subject(Kind.CHECKED_DETAILS, id);
    }

    /** A request whose time is nearly over. */
    public static Subject endingRequest(UUID id) {
      return new Subject(Kind.ENDING_REQUEST, id);
    }

    /** A request whose link works only for some more days. */
    public static Subject endingLink(UUID id) {
      return new Subject(Kind.ENDING_LINK, id);
    }

    /** An answer to a request, and not the request itself: each answer has its own email. */
    public static Subject answer(UUID id) {
      return new Subject(Kind.ANSWER, id);
    }

    /** A request to another business, which this email brings. */
    public static Subject request(UUID id) {
      return new Subject(Kind.REQUEST, id);
    }

    /** One reminder of such a request, and not the request itself: each has its own email. */
    public static Subject reminder(UUID id) {
      return new Subject(Kind.REMINDER, id);
    }

    /** A request to another business that ended. */
    public static Subject endedRequest(UUID id) {
      return new Subject(Kind.ENDED_REQUEST, id);
    }

    /** A request to another business, when what it asked for arrived without us. */
    public static Subject arrivedRequest(UUID id) {
      return new Subject(Kind.ARRIVED_REQUEST, id);
    }

    /** A request whose sender must answer something about its files. */
    public static Subject filesToAnswer(UUID id) {
      return new Subject(Kind.FILES_TO_ANSWER, id);
    }

    /** A request for which no file was accepted. */
    public static Subject refusedFiles(UUID id) {
      return new Subject(Kind.REFUSED_FILES, id);
    }

    /** A request whose files were deleted before the practice got them. */
    public static Subject deletedFiles(UUID id) {
      return new Subject(Kind.DELETED_FILES, id);
    }

    /** The same, when its sender can't send them again. */
    public static Subject goneFiles(UUID id) {
      return new Subject(Kind.GONE_FILES, id);
    }

    /** A request whose files are checked for long, for their sender. */
    public static Subject delayedCheck(UUID id) {
      return new Subject(Kind.DELAYED_CHECK, id);
    }

    /** The same for the practice. */
    public static Subject delayedCheckForPractice(UUID id) {
      return new Subject(Kind.DELAYED_CHECK_FOR_PRACTICE, id);
    }

    /**
     * Files that somebody sent for a request at one time, and that the practice has now. Not the
     * request itself: each time has its own email.
     *
     * @param isComplete whether nothing was left out
     */
    public static Subject sentFiles(UUID id, boolean isComplete) {
      return new Subject(isComplete ? Kind.SENT_FILES : Kind.SENT_FILES_INCOMPLETE, id);
    }

    /** The same files, for the practice that has them now. */
    public static Subject arrivedFiles(UUID id) {
      return new Subject(Kind.ARRIVED_FILES, id);
    }

    /** The same files, once the practice confirmed them, for whoever sent them. */
    public static Subject confirmedFiles(UUID id) {
      return new Subject(Kind.CONFIRMED_FILES, id);
    }

    /** The same for the practice. */
    public static Subject confirmedFilesForPractice(UUID id) {
      return new Subject(Kind.CONFIRMED_FILES_FOR_PRACTICE, id);
    }

    /** The same files, when nobody confirmed them and they are deleted soon. */
    public static Subject endingFiles(UUID id) {
      return new Subject(Kind.ENDING_FILES, id);
    }

    /** A request that has left, for whoever it is about or who signed for that person. */
    public static Subject personSent(UUID id) {
      return new Subject(Kind.PERSON_SENT, id);
    }

    /** A request for which everything has arrived, for the same. */
    public static Subject personArrived(UUID id) {
      return new Subject(Kind.PERSON_ARRIVED, id);
    }

    /** A request with which there is a problem, for the same. */
    public static Subject personProblem(UUID id) {
      return new Subject(Kind.PERSON_PROBLEM, id);
    }

    /** A request that was withdrawn, for the same. */
    public static Subject personWithdrawn(UUID id) {
      return new Subject(Kind.PERSON_WITHDRAWN, id);
    }

    /** One time that a practice was suspended. */
    public static Subject suspension(UUID id) {
      return new Subject(Kind.SUSPENSION, id);
    }

    /** A proposal to replace an address, which a person of the practice can decide. */
    public static Subject waitingChange(UUID id) {
      return new Subject(Kind.WAITING_CHANGE, id);
    }

    /** The same for the Super Admin. */
    public static Subject changeForSuperAdmin(UUID id) {
      return new Subject(Kind.CHANGE_FOR_SUPER_ADMIN, id);
    }

    /** The address that such a proposal replaced. */
    public static Subject replacedAddress(UUID id) {
      return new Subject(Kind.REPLACED_ADDRESS, id);
    }

    /** One alert that files wait too long. */
    public static Subject lateFiles(UUID id) {
      return new Subject(Kind.LATE_FILES, id);
    }

    /** What somebody signs with one form, whichever of its links the email brings. */
    public static Subject formToSign(UUID id) {
      return new Subject(Kind.FORM_TO_SIGN, id);
    }

    /** A code for the form on a public page, which this email brings. */
    public static Subject pageCode(UUID id) {
      return new Subject(Kind.PAGE_CODE, id);
    }

    /** What somebody signed on a public page. */
    public static Subject pageFormSigned(UUID id) {
      return new Subject(Kind.PAGE_FORM_SIGNED, id);
    }

    /** A stored file that isn't what it was. */
    public static Subject changedFile(UUID id) {
      return new Subject(Kind.CHANGED_FILE, id);
    }
  }

  /** Nobody needs to hear of it later. The last try comes long before. */
  private static final Duration NEWS = Duration.ofDays(1);

  /** Another server can have a clock that is a little later. */
  private static final Duration LONGEST_CLAIM = EmailWorker.CLAIM.plus(Duration.ofMinutes(1));

  /**
   * SQL: whether a try was made that nobody knows the end of. The provider can have taken the email
   * although its answer was lost, or the worker stopped before it was written down.
   */
  private static final String IS_UNCLEAR =
      "(state <> 'SENT' AND (tries > refused_tries OR state = 'FAILED' AND refused_tries = 0))";

  /** SQL: whether a worker may be sending it now, with the two places of {@link #setNow}. */
  private static final String IS_TAKEN =
      "(state = 'WAITING' AND tries > 0 AND due_at > ? AND due_at <= ?)";

  private final SecretBox secretBox;
  private final Clock clock;

  public Outbox(SecretBox secretBox, Clock clock) {
    this.secretBox = secretBox;
    this.clock = clock;
  }

  /** The first step, before the transaction, because it may call another service. */
  public ClosedSecret close(String secret) {
    var email = Ids.next(clock.instant());
    return new ClosedSecret(email, secretBox.close(secret.getBytes(StandardCharsets.UTF_8), email));
  }

  String open(ClosedSecret secret) {
    return new String(secretBox.open(secret.closed(), secret.email()), StandardCharsets.UTF_8);
  }

  /**
   * @param validUntil the end of the link or the code. After it, the email isn't sent any more
   */
  public void add(
      Connection connection,
      Subject subject,
      Letter letter,
      String recipient,
      ClosedSecret secret,
      Instant validUntil)
      throws SQLException {
    if (letter.template().secret() == null) {
      throw new IllegalArgumentException(letter.template() + " holds no secret");
    }
    insert(
        connection,
        secret.email(),
        subject.kind().column,
        subject.id(),
        subject.kind() == Subject.Kind.SIGN_IN_RESET ? subject.id() : null,
        letter,
        recipient,
        secret.closed(),
        validUntil,
        clock.instant(),
        null);
  }

  /**
   * Tells somebody what happened to a sign-in, the own one or that of another person, without a
   * link. It takes the place of an earlier email of the same kind about the same person, so there
   * is never more than one for each reader.
   */
  public static void tell(
      Connection connection, UUID person, UUID reader, String recipient, Letter letter, Instant now)
      throws SQLException {
    if (letter.template().secret() != null) {
      throw new IllegalArgumentException(letter.template() + " holds a secret");
    }
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.email WHERE person_id = ? AND reader_id = ? AND template = ?")) {
      change.setObject(1, person);
      change.setObject(2, reader);
      change.setString(3, letter.template().name());
      change.executeUpdate();
    }
    insert(
        connection,
        Ids.next(now),
        Subject.Kind.SIGN_IN_RESET.column,
        person,
        reader,
        letter,
        recipient,
        null,
        now.plus(NEWS),
        now,
        null);
  }

  /**
   * To the Super Admin or the Reply Inbox, without a link or a code. Which address that is is asked
   * only when the email is sent, so it isn't stored with it.
   *
   * @param validUntil after it, the email isn't sent any more
   */
  public void addWithoutAddress(
      Connection connection, Subject subject, Letter letter, Instant validUntil)
      throws SQLException {
    if (!letter.template().audience().isAskedLater()) {
      throw new IllegalArgumentException(letter.template() + " is for somebody else");
    }
    var now = clock.instant();
    insert(
        connection,
        Ids.next(now),
        subject.kind().column,
        subject.id(),
        null,
        letter,
        null,
        null,
        validUntil,
        now,
        null);
  }

  /**
   * How an email introduces itself that a practice sends through us, and what its link is for.
   *
   * @param grant of the link. {@link EmailWorker} makes the link again when it sends, unless it
   *     waits encrypted with the email. Null when the email has none
   */
  public record FromPractice(EmailSender.Sender sender, UUID grant) {}

  /**
   * To another business. When it has a link, nothing in the outbox tells it. One email at most
   * brings the request itself with a grant, and one at most is for each reminder. The database sees
   * to that.
   *
   * @param validUntil after it, the email isn't sent any more
   */
  public void addFromPractice(
      Connection connection,
      Subject subject,
      Letter letter,
      String recipient,
      FromPractice from,
      Instant validUntil)
      throws SQLException {
    addFromPractice(connection, subject, letter, recipient, from, null, validUntil);
  }

  /**
   * The same with a link that was made before, and that waits encrypted with the email.
   *
   * @param secret or null when the link isn't in the outbox
   */
  public void addFromPractice(
      Connection connection,
      Subject subject,
      Letter letter,
      String recipient,
      FromPractice from,
      ClosedSecret secret,
      Instant validUntil)
      throws SQLException {
    var template = letter.template();
    if (!template.isFromPractice()) {
      throw new IllegalArgumentException(template + " doesn't come from a practice");
    }
    // Nothing makes this one again.
    if ((template.secret() == Field.FORM_LINK) != (secret != null)) {
      throw new IllegalArgumentException(template + " and its link don't belong together");
    }
    var now = clock.instant();
    insert(
        connection,
        secret == null ? Ids.next(now) : secret.email(),
        subject.kind().column,
        subject.id(),
        null,
        letter,
        recipient,
        secret == null ? null : secret.closed(),
        validUntil,
        now,
        from);
  }

  /**
   * To another business, from us and not from a practice, so it names none. It has no link and no
   * code.
   *
   * @param validUntil after it, the email isn't sent any more
   */
  public void addFromUs(
      Connection connection, Subject subject, Letter letter, String recipient, Instant validUntil)
      throws SQLException {
    var template = letter.template();
    if (template.audience() != Audience.OUTSIDER
        || template.isFromPractice()
        || template.secret() != null) {
      throw new IllegalArgumentException(template + " is sent in another way");
    }
    var now = clock.instant();
    insert(
        connection,
        Ids.next(now),
        subject.kind().column,
        subject.id(),
        null,
        letter,
        recipient,
        null,
        validUntil,
        now,
        null);
  }

  /**
   * To a private person, from a practice. Once it has left, nothing says any more where it went. So
   * it remembers something that stands for that address, and is asked for by it.
   *
   * @param address what {@link com.filesacross.core.access.LinkKeys#hashesOfAddress} makes of the
   *     recipient
   * @param validUntil after it, the email isn't sent any more
   */
  public void addToPerson(
      Connection connection,
      Subject subject,
      Letter letter,
      String recipient,
      byte[] address,
      EmailSender.Sender sender,
      Instant validUntil)
      throws SQLException {
    if (letter.template().audience() != Audience.PRIVATE_PERSON) {
      throw new IllegalArgumentException(letter.template() + " is for somebody else");
    }
    var now = clock.instant();
    insert(
        connection,
        Ids.next(now),
        subject.kind().column,
        subject.id(),
        null,
        letter,
        recipient,
        null,
        validUntil,
        now,
        new FromPractice(sender, null),
        address);
  }

  /**
   * What is known of one to a private person, also after it left.
   *
   * @param address stands for where it went
   * @param canHaveArrived although it isn't known to have left
   * @param at when it left, or else when it was made
   */
  public record ToPerson(
      UUID id,
      UUID about,
      Template template,
      byte[] address,
      EmailState state,
      boolean canHaveArrived,
      Instant at) {}

  /** All about these, the oldest first. One that was removed isn't among them. */
  public static List<ToPerson> toPersons(Connection connection, Collection<UUID> about)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT e.id, e.about_id, e.template, e.address_hash, %s, %s, e.due_at FROM core.email e
            WHERE e.about_id = ANY (?) AND e.address_hash IS NOT NULL ORDER BY e.id\
            """
                .formatted(EmailState.SQL, IS_UNCLEAR))) {
      question.setArray(1, connection.createArrayOf("uuid", about.toArray()));
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<ToPerson>();
        while (answer.next()) {
          var id = answer.getObject(1, UUID.class);
          var state = EmailState.valueOf(answer.getString(5));
          var hasLeft =
              state != EmailState.NOT_SENT
                  && state != EmailState.TRYING_AGAIN
                  && state != EmailState.FAILED;
          found.add(
              new ToPerson(
                  id,
                  answer.getObject(2, UUID.class),
                  Template.valueOf(answer.getString(3)),
                  answer.getBytes(4),
                  state,
                  answer.getBoolean(6),
                  // The try that sent it was the last one to move this on, by so much.
                  hasLeft
                      ? answer
                          .getObject(7, OffsetDateTime.class)
                          .toInstant()
                          .minus(EmailWorker.CLAIM)
                      : Ids.madeAt(id)));
        }
        return found;
      }
    }
  }

  /**
   * How many of them went, or are to go, to this address. One that was removed is none.
   *
   * @param address with each key
   */
  public static int countToPerson(Connection connection, List<byte[]> address, Instant since)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT count(*) FROM core.email WHERE address_hash = ANY (?) AND id >= ?")) {
      question.setArray(1, connection.createArrayOf("bytea", address.toArray(new byte[0][])));
      question.setObject(2, Ids.first(since));
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getInt(1);
      }
    }
  }

  private static void insert(
      Connection connection,
      UUID id,
      String column,
      UUID about,
      UUID reader,
      Letter letter,
      String recipient,
      byte[] closed,
      Instant validUntil,
      Instant now,
      FromPractice from)
      throws SQLException {
    insert(
        connection,
        id,
        column,
        about,
        reader,
        letter,
        recipient,
        closed,
        validUntil,
        now,
        from,
        null);
  }

  /**
   * @param address stands for where it goes, or null for every kind that doesn't remember it
   */
  private static void insert(
      Connection connection,
      UUID id,
      String column,
      UUID about,
      UUID reader,
      Letter letter,
      String recipient,
      byte[] closed,
      Instant validUntil,
      Instant now,
      FromPractice from,
      byte[] address)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.email (id, template, %s, recipient, subject, body,
              closed_link, valid_until, due_at, reader_id, sender_name, reply_to, grant_id,
              address_hash)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)\
            """
                .formatted(column))) {
      change.setObject(1, id);
      change.setString(2, letter.template().name());
      change.setObject(3, about);
      change.setString(4, recipient);
      change.setString(5, letter.subject());
      change.setString(6, letter.body());
      change.setBytes(7, closed);
      change.setObject(8, validUntil.atOffset(ZoneOffset.UTC));
      change.setObject(9, now.atOffset(ZoneOffset.UTC));
      change.setObject(10, reader, Types.OTHER);
      change.setString(11, from == null ? null : from.sender().name());
      change.setString(12, from == null ? null : from.sender().replyTo());
      change.setObject(13, from == null ? null : from.grant(), Types.OTHER);
      change.setBytes(14, address);
      change.executeUpdate();
    }
  }

  /** Whoever left the practice, or is Staff now, hears nothing more of the others in it. */
  public static void removeNewsTo(Connection connection, UUID reader) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.email WHERE reader_id = ? AND person_id <> reader_id")) {
      change.setObject(1, reader);
      change.executeUpdate();
    }
  }

  /** What became of the newest one, or nothing when there is none any more. */
  public static Optional<EmailState> stateOf(Connection connection, Subject subject)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT %s FROM core.email e WHERE e.%s = ? AND e.template = ? ORDER BY e.id DESC LIMIT 1"
                .formatted(EmailState.SQL, subject.kind().column))) {
      question.setObject(1, subject.id());
      question.setString(2, subject.kind().template.name());
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(EmailState.valueOf(answer.getString(1)))
            : Optional.empty();
      }
    }
  }

  /** The same, when only those count that were made since then. */
  public static Optional<EmailState> stateOf(Connection connection, Subject subject, Instant since)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT %s FROM core.email e WHERE e.%s = ? AND e.template = ? AND e.id >= ?
            ORDER BY e.id DESC LIMIT 1\
            """
                .formatted(EmailState.SQL, subject.kind().column))) {
      question.setObject(1, subject.id());
      question.setString(2, subject.kind().template.name());
      question.setObject(3, Ids.first(since));
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(EmailState.valueOf(answer.getString(1)))
            : Optional.empty();
      }
    }
  }

  /** An email and what became of it. A later one has a later ID. */
  public record Made(UUID id, EmailState state) {}

  /** The newest one, or nothing when there is none any more. */
  public static Optional<Made> newestOf(Connection connection, Subject subject)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT e.id, %s FROM core.email e WHERE e.%s = ? AND e.template = ?
            ORDER BY e.id DESC LIMIT 1\
            """
                .formatted(EmailState.SQL, subject.kind().column))) {
      question.setObject(1, subject.id());
      question.setString(2, subject.kind().template.name());
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Made(answer.getObject(1, UUID.class), EmailState.valueOf(answer.getString(2))))
            : Optional.empty();
      }
    }
  }

  /** How many there are of these that were made since then. One that was removed is none. */
  public static int countSince(Connection connection, Collection<Subject> subjects, Instant since)
      throws SQLException {
    var count = 0;
    for (var subject : subjects) {
      try (var question =
          connection.prepareStatement(
              "SELECT count(*) FROM core.email WHERE %s = ? AND template = ? AND id >= ?"
                  .formatted(subject.kind().column))) {
        question.setObject(1, subject.id());
        question.setString(2, subject.kind().template.name());
        question.setObject(3, Ids.first(since));
        try (var answer = question.executeQuery()) {
          answer.next();
          count += answer.getInt(1);
        }
      }
    }
    return count;
  }

  /** Whether the last one never went out, and nothing tries it again. */
  public static boolean hasFailed(Connection connection, Subject subject) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT coalesce(bool_and(state = 'FAILED'), false) FROM core.email WHERE %s = ? AND template = ?"
                .formatted(subject.kind().column))) {
      question.setObject(1, subject.id());
      question.setString(2, subject.kind().template.name());
      try (var answer = question.executeQuery()) {
        return answer.next() && answer.getBoolean(1);
      }
    }
  }

  /** Whether there is one that reached the provider, or still can. */
  public static boolean isWaitingOrSent(Connection connection, Subject subject)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT count(*) FROM core.email WHERE %s = ? AND template = ? AND state <> 'FAILED'"
                .formatted(subject.kind().column))) {
      question.setObject(1, subject.id());
      question.setString(2, subject.kind().template.name());
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getInt(1) > 0;
      }
    }
  }

  /** Whether whoever an email is for can have got it. */
  public enum Departure {
    /** No try was made, or the provider surely refused each one. */
    NONE,
    /** A worker may be sending one at this moment. */
    PERHAPS,
    /** A try was made, and nobody will ever know what came of it, unless another one succeeds. */
    UNKNOWN,
    LEFT
  }

  /**
   * Of the emails with a link for this, also those that only remind of it. Whether one arrived is
   * another question.
   *
   * @param subject what the links are for
   * @param grant only those with the link of this one, or null for all
   */
  public Departure departureOf(Connection connection, UUID subject, UUID grant)
      throws SQLException {
    return departureOf(connection, subject, grant, null);
  }

  /** The same for all the links, but only of the emails that were made after this one. */
  public Departure departureAfter(Connection connection, UUID subject, UUID email)
      throws SQLException {
    return departureOf(connection, subject, null, email);
  }

  private Departure departureOf(Connection connection, UUID subject, UUID grant, UUID after)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT coalesce(bool_or(state = 'SENT'), false), coalesce(bool_or(%s), false),
              coalesce(bool_or(%s), false)
            FROM core.email WHERE grant_id IN (SELECT g.id FROM core.access_grant g
              WHERE g.subject_id = ? AND (?::uuid IS NULL OR g.id = ?))
              AND (?::uuid IS NULL OR id > ?)\
            """
                .formatted(IS_TAKEN, IS_UNCLEAR))) {
      setNow(question, 1);
      question.setObject(3, subject);
      question.setObject(4, grant, Types.OTHER);
      question.setObject(5, grant, Types.OTHER);
      question.setObject(6, after, Types.OTHER);
      question.setObject(7, after, Types.OTHER);
      return departureOf(question);
    }
  }

  /** The same for one of them alone. */
  public Departure departureOf(Connection connection, Subject subject) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT coalesce(bool_or(state = 'SENT'), false), coalesce(bool_or(%s), false),
              coalesce(bool_or(%s), false)
            FROM core.email WHERE %s = ? AND template = ?\
            """
                .formatted(IS_TAKEN, IS_UNCLEAR, subject.kind().column))) {
      setNow(question, 1);
      question.setObject(3, subject.id());
      question.setString(4, subject.kind().template.name());
      return departureOf(question);
    }
  }

  private static Departure departureOf(PreparedStatement question) throws SQLException {
    try (var answer = question.executeQuery()) {
      answer.next();
      if (answer.getBoolean(1)) {
        return Departure.LEFT;
      }
      if (answer.getBoolean(2)) {
        return Departure.PERHAPS;
      }
      return answer.getBoolean(3) ? Departure.UNKNOWN : Departure.NONE;
    }
  }

  private void setNow(PreparedStatement question, int place) throws SQLException {
    var now = clock.instant();
    question.setObject(place, now.atOffset(ZoneOffset.UTC));
    question.setObject(place + 1, now.plus(LONGEST_CLAIM).atOffset(ZoneOffset.UTC));
  }

  /** Whatever there is about these, which are deleted for good (AD-6). */
  public static void delete(Connection connection, Collection<UUID> about) throws SQLException {
    ForGood.delete(connection, "core.email", "about_id", about);
  }

  /**
   * Its subject ended, so what hasn't left says something wrong. What left stays, for reports. So
   * does one that a worker may be sending at this moment: when it has left, that is written down,
   * and when it hasn't, the worker asks before the next try whether one of a module is still valid.
   *
   * <p>One to another business that was tried before stays too, without its address and its words,
   * because it can have arrived. {@link #departureOf} says so.
   *
   * @return whether one was deleted that still waited. False when there was none, or only one that
   *     stays as said above: that has left, may be leaving now, or can have arrived
   */
  public boolean removeWaiting(Connection connection, Subject subject) throws SQLException {
    endTried(connection, subject);
    return deleteWaiting(connection, subject);
  }

  /** What became of one that waited, when it is no news any more. */
  public enum Ended {
    /** There was none, or only one that has left or may be leaving now. */
    NOTHING,
    NEVER_LEFT,
    /** It was tried, and nobody knows whether it arrived. */
    PERHAPS_LEFT
  }

  /** The same, for whoever must know what became of it. */
  public Ended endWaiting(Connection connection, Subject subject) throws SQLException {
    var tried = endTried(connection, subject);
    return deleteWaiting(connection, subject) && tried == Ended.NOTHING ? Ended.NEVER_LEFT : tried;
  }

  private Ended endTried(Connection connection, Subject subject) throws SQLException {
    if (subject.kind().template.isFromPractice()) {
      try (var change =
          connection.prepareStatement(
              """
              %s WHERE %s = ? AND template = ? AND state = 'WAITING' AND tries > 0 AND NOT %s
              RETURNING tries > refused_tries\
              """
                  .formatted(EmailWorker.FINISH, subject.kind().column, IS_TAKEN))) {
        change.setObject(1, subject.id());
        change.setString(2, subject.kind().template.name());
        setNow(change, 3);
        try (var answer = change.executeQuery()) {
          var ended = Ended.NOTHING;
          while (answer.next()) {
            ended =
                answer.getBoolean(1) || ended == Ended.PERHAPS_LEFT
                    ? Ended.PERHAPS_LEFT
                    : Ended.NEVER_LEFT;
          }
          return ended;
        }
      }
    }
    return Ended.NOTHING;
  }

  private boolean deleteWaiting(Connection connection, Subject subject) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.email WHERE %s = ? AND template = ? AND state = 'WAITING' AND NOT %s"
                .formatted(subject.kind().column, IS_TAKEN))) {
      change.setObject(1, subject.id());
      change.setString(2, subject.kind().template.name());
      setNow(change, 3);
      return change.executeUpdate() > 0;
    }
  }

  /** Its subject ended or gets another email. Nothing of it stays, also when it waits. */
  public static void remove(Connection connection, Subject subject) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.email WHERE %s = ? AND template = ?"
                .formatted(subject.kind().column))) {
      change.setObject(1, subject.id());
      change.setString(2, subject.kind().template.name());
      change.executeUpdate();
    }
  }

  /** The same for many codes of public pages at once. */
  public static void removePageCodes(Connection connection, Collection<UUID> codes)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.email WHERE about_id = ANY (?) AND template = ?")) {
      change.setArray(1, connection.createArrayOf("uuid", codes.toArray()));
      change.setString(2, Template.PAGE_CODE.name());
      change.executeUpdate();
    }
  }
}
