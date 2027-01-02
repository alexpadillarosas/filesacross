package com.filesacross.transfers.requests;

import com.filesacross.core.access.Grants.EndReason;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.gate.SigningDevice;
import com.filesacross.core.history.HistoryEntry;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * What happened to a Request. Whatever this release doesn't know, because a later one wrote it, is
 * null or left out.
 *
 * @param actorName or null when nobody of the practice did it, or somebody without a name
 * @param from the status before, or null
 * @param to the status afterwards, or null
 * @param reason why it was closed, or null
 * @param choice what Staff chose as the reason, or null
 * @param answer what the Old Practice answered, or null. Never with its reason
 * @param problem what the Patient said is wrong with the form, or null
 * @param ended why the form was closed unsigned, or null
 * @param method how the form was signed, or null
 * @param signedBy who signed the form, or for whom of them an email was, or null
 * @param device that the code or the form was for, or null
 * @param checkBefore how the Patient had been checked, or null
 * @param checkAfter how the Patient is checked since then, or null
 * @param wrongDates how many wrong dates of birth were given before that, or null
 * @param files how many the Old Practice sent, or how many of them the entry is about, or null.
 *     Never which
 * @param sentAs what it said that they are, or null
 * @param refused why they weren't accepted, or null
 * @param returned why they aren't sent any more, or null
 * @param saidBy the name that somebody of the Old Practice typed who said whose files these are, or
 *     null. It is in no History
 * @param notSent why it wasn't sent after somebody had pressed "Send", or null
 * @param dayBefore the last day to sign or to send it before, or of the link, or until which the
 *     reminders were paused, or null
 * @param dayAfter the same since then, or the day that the Old Practice chose, also of the reminder
 *     that was made for it, or null
 * @param reminder which one with the same link it is about, or null. One that the Old Practice
 *     asked for has no number
 * @param isEarlierSending whether it is about the email of a sending that wasn't the last one then
 * @param emailProblem what went wrong with the email that brought the form, or null
 * @param leftOut how many files were missing of what the practice got, or null
 * @param file the number of the one that somebody downloaded, or said whose it is, or null. Never
 *     its name
 * @param round with which time something was received it came, or null
 * @param receipt which receipt never arrived, or null
 * @param blocked how many files were deleted that nobody could confirm, because a virus was found
 *     in them, or null
 * @param callTo whom somebody put off phoning, or null
 * @param told what somebody told the Patient, or whoever signed, on the phone, or what an email to
 *     them said or was to say, or null
 * @param notTold why that email told nobody, or null
 * @param version that stands on the form on paper that it is about, or null
 * @param whose whose file somebody of the practice said that it is, or null
 * @param notReached whom an email about blocked files didn't reach, or null
 */
public record RequestHistoryEntry(
    UUID id,
    RequestEvent event,
    Instant at,
    HistoryActor actor,
    String actorName,
    Status from,
    Status to,
    ClosedReason reason,
    CloseChoice choice,
    AnswerKind answer,
    FormProblem problem,
    EndReason ended,
    SigningMethod method,
    SignedBy signedBy,
    SigningDevice device,
    PatientCheckKind checkBefore,
    PatientCheckKind checkAfter,
    Integer wrongDates,
    Integer files,
    DeliveryKind sentAs,
    RefusedWhy refused,
    ReturnedWhy returned,
    String saidBy,
    NotSent notSent,
    LocalDate dayBefore,
    LocalDate dayAfter,
    List<PackPart> changed,
    Integer reminder,
    boolean isEarlierSending,
    FormEmailProblem emailProblem,
    Integer leftOut,
    Integer file,
    Integer round,
    ReceiptKind receipt,
    Integer blocked,
    CallAbout callTo,
    PatientMessage told,
    PatientMessages.NotTold notTold,
    Integer version,
    FileAnswer whose,
    BlockedReader notReached) {

  /** Never a name, because this can get into a log. */
  @Override
  public String toString() {
    return "RequestHistoryEntry " + id + " " + event + (to == null ? "" : " " + to);
  }

  /**
   * @param confirmations who said whose files these are, by the moment
   */
  static RequestHistoryEntry of(HistoryEntry entry, Map<Instant, String> confirmations) {
    var event = Known.of(RequestEvent.class, entry.type());
    var reason = entry.reason();
    // What a reason means depends on the event, because the same word can be in each of the lists.
    return new RequestHistoryEntry(
        entry.id(),
        event,
        entry.at(),
        HistoryActor.of(entry),
        entry.actorName(),
        Known.of(Status.class, entry.oldStatus()),
        Known.of(Status.class, entry.newStatus()),
        event == RequestEvent.REQUEST_STATUS_CHANGED ? Known.of(ClosedReason.class, reason) : null,
        // A choice belongs to whoever made it: Staff who closed it, or an Old Practice.
        Status.CLOSED.name().equals(entry.newStatus())
            ? Known.of(CloseChoice.class, entry.choice())
            : null,
        Status.CLOSED.name().equals(entry.newStatus())
            ? null
            : Known.of(AnswerKind.class, entry.choice()),
        event == RequestEvent.SIGNING_RETURNED ? Known.of(FormProblem.class, reason) : null,
        event == RequestEvent.SIGNING_ENDED ? Known.of(EndReason.class, reason) : null,
        event == RequestEvent.SIGNING_FINISHED
            ? Known.of(SigningMethod.class, entry.method())
            : null,
        event == RequestEvent.SIGNING_FINISHED || isEmailToPerson(event) ? signedBy(entry) : null,
        event != null && event.isOnADevice() ? deviceOf(entry) : null,
        Known.of(PatientCheckKind.class, entry.oldPrivatePersonCheck()),
        Known.of(PatientCheckKind.class, entry.newPrivatePersonCheck()),
        event == RequestEvent.SIGNING_ENDED ? entry.wrongTries() : null,
        event != null && event.isAboutFiles() ? entry.files() : null,
        event == RequestEvent.RECORDS_SENT ? Known.of(DeliveryKind.class, entry.choice()) : null,
        event == RequestEvent.FILES_REFUSED ? Known.of(RefusedWhy.class, reason) : null,
        event == RequestEvent.FILES_RETURNED ? Known.of(ReturnedWhy.class, reason) : null,
        event == RequestEvent.FILES_CONFIRMED ? confirmations.get(entry.at()) : null,
        event == RequestEvent.SENDING_STOPPED ? Known.of(NotSent.class, reason) : null,
        entry.oldDeadline(),
        entry.newDeadline(),
        entry.changed().stream()
            .map(part -> Known.of(PackPart.class, part))
            .filter(Objects::nonNull)
            .toList(),
        event == RequestEvent.FILES_RECEIVED
                || isAboutOneFile(event)
                || isEndOfFiles(event)
                || isAboutAVersion(event)
            ? null
            : entry.number(),
        RequestEmails.WhichSending.EARLIER.name().equals(entry.choice()),
        event == RequestEvent.SIGNING_LINK_RETURNED
            ? Known.of(FormEmailProblem.class, reason)
            : null,
        event == RequestEvent.FILES_RECEIVED ? entry.number() : null,
        isAboutOneFile(event) ? entry.number() : null,
        isAboutOneFile(event) || event == RequestEvent.UNCONFIRMED_FILES_DELETED
            ? entry.round()
            : null,
        event == RequestEvent.RECEIPT_NOT_DELIVERED ? receiptOf(entry) : null,
        isEndOfFiles(event) ? entry.number() : null,
        event == RequestEvent.CALL_AGAIN_CHOSEN ? Known.of(CallAbout.class, entry.choice()) : null,
        event == RequestEvent.PERSON_TOLD || isEmailToPerson(event)
            ? Known.of(PatientMessage.class, entry.choice())
            : null,
        event == RequestEvent.PERSON_NOT_EMAILED
            ? Known.of(PatientMessages.NotTold.class, reason)
            : null,
        isAboutAVersion(event) ? entry.number() : null,
        event == RequestEvent.FILE_ANSWERED ? Known.of(FileAnswer.class, entry.choice()) : null,
        event == RequestEvent.BLOCKED_EMAIL_NOT_DELIVERED
            ? Known.of(BlockedReader.class, entry.choice())
            : null);
  }

  private static boolean isAboutOneFile(RequestEvent event) {
    return event == RequestEvent.FILE_DOWNLOADED || event == RequestEvent.FILE_ANSWERED;
  }

  private static boolean isEmailToPerson(RequestEvent event) {
    return event == RequestEvent.PERSON_EMAILED || event == RequestEvent.PERSON_NOT_EMAILED;
  }

  private static boolean isEndOfFiles(RequestEvent event) {
    return event == RequestEvent.RECEIVED_FILES_CONFIRMED
        || event == RequestEvent.UNCONFIRMED_FILES_DELETED;
  }

  /** At first there was only one kind, and the entries didn't say so. */
  private static ReceiptKind receiptOf(HistoryEntry entry) {
    return entry.choice() == null
        ? ReceiptKind.SENDING
        : Known.of(ReceiptKind.class, entry.choice());
  }

  private static boolean isAboutAVersion(RequestEvent event) {
    return event == RequestEvent.FORM_PRINTED || event == RequestEvent.PAPER_FORM_CONFIRMED;
  }

  /** At first only Patients could sign, without help, and the entries didn't say so. */
  private static SignedBy signedBy(HistoryEntry entry) {
    return entry.signer() == null ? SignedBy.PATIENT : Known.of(SignedBy.class, entry.signer());
  }

  /** At first there were only tablets, and the entries didn't say so. */
  private static SigningDevice deviceOf(HistoryEntry entry) {
    return entry.device() == null
        ? SigningDevice.TABLET
        : Known.of(SigningDevice.class, entry.device());
  }
}
