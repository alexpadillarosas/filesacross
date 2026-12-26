package com.filesacross.transfers.requests;

import com.filesacross.core.gate.SigningDevice;
import com.filesacross.transfers.directory.DirectoryEntry;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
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
    SignedForm signedForm,
    List<Request> requests) {

  /** The file that {@link SignedForms} opens. */
  public record SignedForm(Instant at, SigningMethod method, SigningDevice device) {}

  /**
   * @param reference for people, such as 7KQ-4TX
   * @param status null when only a later release knows it. As far as we know, it hasn't ended
   * @param reason why it was closed, or null, also as above
   */
  public record Request(
      UUID id, String reference, Status status, ClosedReason reason, DirectoryEntry oldPractice) {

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
