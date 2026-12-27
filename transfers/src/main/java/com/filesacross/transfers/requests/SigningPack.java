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
   */
  public record SignedForm(
      Instant at,
      SigningMethod method,
      SigningDevice device,
      WhoSigns who,
      SignerCheck check,
      boolean isNamedLikePatient) {}

  /**
   * @param reference for people, such as 7KQ-4TX
   * @param status null when only a later release knows it. As far as we know, it hasn't ended
   * @param reason why it was closed, or null, also as above
   * @param choice what Staff chose as the reason, or null, also as above
   */
  public record Request(
      UUID id,
      String reference,
      Status status,
      ClosedReason reason,
      CloseChoice choice,
      DirectoryEntry oldPractice) {

    private boolean isFinished() {
      return status != null && status.isFinished();
    }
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
   * anything is sent again.
   */
  public boolean canCheckPatient() {
    return state() != State.ENDED && !(wasSent && isPatientChecked());
  }

  /** Whether Staff closed one because they don't believe that this person is the Patient. */
  public boolean isNotBelieved() {
    return requests.stream().anyMatch(request -> request.choice() == CloseChoice.NOT_BELIEVED);
  }

  /** Whether Staff can record now whom they checked, or correct it. */
  public boolean canCheckSigner() {
    return signer() != null && state() != State.ENDED && !wasSent;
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

  boolean says(PatientDetails otherPatient, LocalDate otherAppointment, Collection<UUID> entries) {
    return patient.equals(otherPatient)
        && Objects.equals(appointment, otherAppointment)
        && chosen().equals(withoutComplete(entries));
  }
}
