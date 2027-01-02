package com.filesacross.transfers.requests;

import com.filesacross.transfers.directory.DirectoryEntry;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * One row of "Needs you": something that waits for somebody of the practice, with one next step.
 * Only the fields for it ever hold a name or a number of a Patient or Signer, so that a page can
 * leave them out.
 *
 * @param id the same each time, as long as it is the same task
 * @param step that of the first reason
 * @param isCall whether somebody must phone
 * @param request null for an address, and so are the next two and the appointment
 * @param pack its form
 * @param patient the name, or null
 * @param oldPractice also of a call to the Patient, and the one whose address it is
 * @param callName whom to phone: the Patient, or whoever signed. Null when it is the Old Practice,
 *     when nobody must phone, and when nothing says who signed
 * @param isSigner whether that is somebody else than the Patient
 * @param isStillToSign as {@link PatientContact.Found} says it
 * @param phone of whoever to phone, or null when it isn't a call, or no number is known
 * @param reasons each with what its words need. Never the key
 * @param since for the order: the oldest comes first
 */
public record Task(
    String id,
    TaskStep step,
    boolean isCall,
    UUID request,
    UUID pack,
    String reference,
    String patient,
    DirectoryEntry oldPractice,
    String callName,
    boolean isSigner,
    boolean isStillToSign,
    String phone,
    List<Need> reasons,
    boolean isUrgent,
    LocalDate appointment,
    Instant since) {

  /** Whether it is about the address of an Old Practice and no Request. */
  public boolean isAboutAddress() {
    return request == null;
  }

  /** Never a name or a number, because this can get into a log. */
  @Override
  public String toString() {
    return "Task " + id + " " + reasons;
  }
}
