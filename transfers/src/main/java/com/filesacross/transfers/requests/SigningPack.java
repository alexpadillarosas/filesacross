package com.filesacross.transfers.requests;

import com.filesacross.core.gate.SigningDevice;
import com.filesacross.transfers.directory.DirectoryEntry;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * What one signature is for (AD-15), as the people of the practice see it.
 *
 * @param version goes up with each change, so that an older page or form is noticed
 * @param appointment or null. Only for the practice itself: never on a form, in an email or for an
 *     Old Practice
 * @param isSigned from the first signature on, whatever happens to the Requests afterwards
 * @param patientCheck the last one, also when it doesn't count any more, or null
 * @param wasSent whether anything of it was ever sent, so that what was checked for that stays
 * @param signedForm or null when nobody signed it here
 * @param requests one for each Old Practice, also those that ended
 */
public record SigningPack(
    UUID id,
    int version,
    PatientDetails patient,
    LocalDate appointment,
    Instant preparedAt,
    boolean isSigned,
    PatientCheck patientCheck,
    boolean wasSent,
    SignedForm signedForm,
    List<Request> requests) {

  /**
   * The file that {@link SignedForms} opens.
   *
   * @param who null when somebody signed for the Patient and nothing says who that was
   * @param check of whoever signed for the Patient, or null when Staff haven't recorded one
   * @param isNamedLikePatient whether whoever signed for the Patient has the same name
   * @param emailedTo where the link went with which it was signed, or null when it was no link
   */
  public record SignedForm(
      Instant at,
      SigningMethod method,
      SigningDevice device,
      WhoSigns who,
      SignerCheck check,
      boolean isNamedLikePatient,
      EmailedTo emailedTo) {}

  /**
   * @param by who sent it, or null when that person has no name
   */
  public record EmailedTo(String address, Instant at, String by) {}

  /**
   * @param reference for people, such as 7KQ-4TX
   * @param status null when only a later release knows it. As far as we know, it hasn't ended
   * @param reason why it was closed, or null, also as above
   * @param choice what Staff chose as the reason, or null, also as above
   * @param namedAs the entry that the Signed Form names, when it was merged with that of the Old
   *     Practice afterwards, or null
   * @param staying the entry that this one is going to, when its own was merged and it hasn't moved
   *     yet, or null
   * @param closing what to know before somebody closes it for a corrected form, or null when it
   *     isn't ready to send, or nobody asked
   */
  public record Request(
      UUID id,
      String reference,
      Status status,
      ClosedReason reason,
      CloseChoice choice,
      DirectoryEntry oldPractice,
      DirectoryEntry namedAs,
      DirectoryEntry staying,
      Closing closing) {

    public boolean isFinished() {
      return status != null && status.isFinished();
    }

    Request with(Closing now) {
      return new Request(id, reference, status, reason, choice, oldPractice, namedAs, staying, now);
    }
  }

  /**
   * @param since when it got its status, which goes back with the button
   * @param reopening whether it can be opened again afterwards
   */
  public record Closing(Instant since, OpenedRequest.Reopen reopening) {}

  SigningPack with(List<Request> now) {
    return new SigningPack(
        id,
        version,
        patient,
        appointment,
        preparedAt,
        isSigned,
        patientCheck,
        wasSent,
        signedForm,
        now);
  }

  /** What can still be changed. */
  public enum State {
    /** Everything. */
    WAITING_FOR_SIGNATURE,
    /** Only the appointment. */
    SIGNED,
    /** Nothing, because every Request ended. */
    ENDED
  }

  public State state() {
    if (requests.stream().allMatch(Request::isFinished)) {
      return State.ENDED;
    }
    return isSigned ? State.SIGNED : State.WAITING_FOR_SIGNATURE;
  }

  /** Whoever signed for the Patient, or null when that isn't known, or nobody did. */
  WhoSigns.SomeoneElse signer() {
    return signedForm != null && signedForm.who() instanceof WhoSigns.SomeoneElse one ? one : null;
  }

  /**
   * What Staff must still do before anything of it can be sent. This is the one rule for it. It
   * asks what the pack says, so that a signature about which something is missing here is never
   * taken for the Patient's own. Empty doesn't mean that anybody has signed.
   */
  public Set<MissingForSending> missing() {
    var missing = EnumSet.noneOf(MissingForSending.class);
    if (!isPatientChecked()) {
      missing.add(MissingForSending.PATIENT_CHECK);
    }
    if (patient.someoneElseSigns() && (signer() == null || signedForm.check() == null)) {
      missing.add(MissingForSending.SIGNER_CHECK);
    }
    return missing;
  }

  /** Whether a check of the Patient counts now. */
  boolean isPatientChecked() {
    return patientCheck != null && patientCheck.counts();
  }

  /**
   * Whether Staff can record now that they checked the Patient, change that, or withdraw it. Once
   * something was sent, one that counts stays. When none counts, another one is needed before
   * anything is sent again. What came from the website must be accepted first. Once every Request
   * has ended, only to ask for more files.
   */
  public boolean canCheckPatient() {
    return state() == State.ENDED
        ? isOnlyForMoreFiles() && !isPatientChecked()
        : !isNewFromWebsite() && !(wasSent && isPatientChecked());
  }

  /**
   * Whether somebody can only ask for more files here (FR-26): nothing of it is open any more, but
   * a Record that came is from a signature that still counts. Then a check of the Patient that is
   * missing can be recorded, or nobody could ever ask. Nothing else of it can change. The check of
   * whoever signed is never missing then, because nobody can take it away.
   */
  private boolean isOnlyForMoreFiles() {
    return isSigned && requests.stream().anyMatch(request -> request.status() == Status.COMPLETE);
  }

  /** Whether Staff must still look at what somebody signed on the public page. */
  private boolean isNewFromWebsite() {
    return requests.stream().anyMatch(request -> request.status() == Status.NEW_FROM_WEBSITE);
  }

  /** Whether Staff closed one because they don't believe that this person is the Patient. */
  public boolean isNotBelieved() {
    return requests.stream().anyMatch(request -> request.choice() == CloseChoice.NOT_BELIEVED);
  }

  /** Whether Staff can record now whom they checked, or correct it. */
  public boolean canCheckSigner() {
    return signer() != null && state() != State.ENDED && !isNewFromWebsite() && !wasSent;
  }

  /** The Old Practices that the form names. A Request that has ended isn't on it. */
  Set<UUID> chosen() {
    return entries(request -> !request.isFinished());
  }

  /** The same in the order of the pages. */
  List<DirectoryEntry> stillAsked() {
    return requests.stream()
        .filter(request -> !request.isFinished())
        .map(Request::oldPractice)
        .toList();
  }

  /** Of these, those that can be chosen: not where the Record has arrived already. */
  Set<UUID> withoutComplete(Collection<UUID> entries) {
    var rest = new HashSet<>(entries);
    rest.removeAll(entries(request -> request.status() == Status.COMPLETE));
    return rest;
  }

  private Set<UUID> entries(Predicate<Request> which) {
    return requests.stream()
        .filter(which)
        .map(request -> request.oldPractice().id())
        .collect(Collectors.toSet());
  }

  /**
   * Whether it says the same as a form. An entry that was merged since is the same as the one that
   * stays, so that a repeated form isn't taken for another one after its Request has moved. But two
   * Old Practices are never the same as one, because then somebody takes one of them away.
   *
   * @param standing the entries of the form, with those that stay instead of those that were merged
   */
  boolean says(
      PatientDetails otherPatient,
      LocalDate otherAppointment,
      Collection<UUID> entries,
      Set<UUID> standing) {
    var others = withoutComplete(entries);
    return patient.equals(otherPatient)
        && Objects.equals(appointment, otherAppointment)
        && (chosen().equals(others)
            || chosen().size() == others.size()
                && stillAsked().stream()
                    .map(DirectoryEntry::standing)
                    .collect(Collectors.toSet())
                    .equals(withoutComplete(standing)));
  }

  /**
   * The entries of a form as this pack has them: the one that stays means a Request of this pack
   * whose own entry was merged with it and that hasn't moved yet. Otherwise a corrected form would
   * ask the same Old Practice twice.
   */
  List<UUID> asNamedHere(List<UUID> entries) {
    var here = chosen();
    return entries.stream()
        .map(entry ->
            here.contains(entry)
                ? entry
                : stillAsked().stream()
                    .filter(one -> entry.equals(one.sameAs()) && !entries.contains(one.id()))
                    .map(DirectoryEntry::id)
                    .findFirst()
                    .orElse(entry))
        .toList();
  }

  /** The first Old Practice that the form names and that FilesAcross didn't accept, or nothing. */
  Optional<DirectoryEntry> rejected() {
    return stillAsked().stream().filter(DirectoryEntry::isRejected).findFirst();
  }

  /**
   * Two entries of the form that are the same Old Practice, or nothing. Staff must take one of them
   * away.
   *
   * @param merged one that was merged
   * @param other the one that stays, or another one that was merged with it
   */
  record SameTwo(DirectoryEntry merged, DirectoryEntry other) {}

  /** The first two that the form names, or nothing. */
  Optional<SameTwo> twice() {
    var asked = stillAsked();
    // Of two that are the same, at least one was merged.
    return asked.stream()
        .filter(one -> one.sameAs() != null)
        .flatMap(one ->
            asked.stream()
                .filter(other -> !other.id().equals(one.id()))
                .filter(other -> other.standing().equals(one.standing()))
                .map(other -> new SameTwo(one, other)))
        .findFirst();
  }

  /** How far the other Request for the same Old Practice is. */
  public enum Twice {
    OPEN,
    COMPLETE
  }

  /**
   * Whether another Request of it is for the same Old Practice, under another name. Null when there
   * is none. One that was closed doesn't count, but one that is complete does, as in {@link
   * SendingConditions#IS_TWICE}: nobody is asked again for what they have given.
   */
  public Twice twice(Request one) {
    if (one.isFinished()) {
      return null;
    }
    var others =
        requests.stream()
            .filter(other -> !other.id().equals(one.id()) && other.status() != Status.CLOSED)
            .filter(other -> other.oldPractice().standing().equals(one.oldPractice().standing()))
            .toList();
    if (others.isEmpty()) {
      return null;
    }
    return others.stream().anyMatch(other -> other.status() == Status.COMPLETE)
        ? Twice.COMPLETE
        : Twice.OPEN;
  }

  /** Whether somebody can sign it as it is. Otherwise Staff correct it first. */
  boolean canBeSigned() {
    return state() == State.WAITING_FOR_SIGNATURE && rejected().isEmpty() && twice().isEmpty();
  }
}
