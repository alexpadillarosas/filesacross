package com.filesacross.transfers.requests;

import com.filesacross.core.access.Grants.EndReason;
import com.filesacross.core.email.EmailState;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * What the Super Admin sees of one Request: everything of one moment, and nothing that isn't here
 * (FR-31, Q-57).
 *
 * @param asOf when it was read
 * @param closedReason or null
 * @param notSent why it wasn't sent after somebody had pressed "Send", or null
 * @param signBy the end of the time to sign it, or null when that doesn't count now
 * @param sendBy the same for sending it
 * @param deleteAt when it is deleted, or null
 * @param isSuspended whether its practice is, so that much of this waits on purpose
 * @param emails the newest first
 * @param areEmailsLeft whether there are older ones, which aren't shown
 * @param files the newest first
 * @param areFilesLeft whether there are older ones, which aren't shown
 * @param history the newest first
 * @param isMoreLeft whether there are older entries, which aren't shown
 * @param notShown how many entries this release doesn't know
 */
public record SupportView(
    Instant asOf,
    SupportRequest request,
    String patientName,
    LocalDate dateOfBirth,
    ClosedReason closedReason,
    NotSent notSent,
    Instant signBy,
    Instant sendBy,
    Instant deleteAt,
    boolean isSuspended,
    List<Email> emails,
    boolean areEmailsLeft,
    List<File> files,
    boolean areFilesLeft,
    List<Entry> history,
    boolean isMoreLeft,
    int notShown) {

  /**
   * @param email null when only a later release knows it
   * @param state null when only a later release knows it
   */
  public record Email(SupportEmail email, Instant madeAt, EmailState state) {}

  /** Where a file is. */
  public enum SupportFileState {
    UPLOADING,
    SCANNING,
    CHECKING,
    /** The sender must say whose it is. */
    NEEDS_CONFIRMATION,
    CLEARED,
    /** The practice has it. */
    PASSED,
    /** The practice has it, but nobody can open it, because a virus was found. */
    BLOCKED,
    REMOVING,
    REFUSED
  }

  /**
   * @param round with which time it came, or null for the scan of a form on paper
   * @param number that the practice sees, or null before it has the file
   * @param state null when only a later release knows it
   * @param since or null when nothing says it
   * @param why it was refused, or null
   */
  public record File(
      Integer round,
      Integer number,
      SupportFileState state,
      Instant since,
      long size,
      SupportRefusal why) {}

  /**
   * As {@link com.filesacross.core.files.RefusedWhy}, but whether a file seemed to be about
   * somebody else isn't said.
   */
  public enum SupportRefusal {
    VIRUS,
    PASSWORD,
    NOT_SCANNABLE,
    NOT_ACCEPTED,
    WRONG_KIND,
    DAMAGED,
    TOO_MUCH,
    /** One for everything that is about whose it is. */
    DOES_NOT_FIT
  }

  /** Who did something. Never which person. */
  public enum SupportBy {
    STAFF,
    FILESACROSS,
    /** The Patient, whoever signed, or the Old Practice. */
    VISITOR,
    ITSELF
  }

  /**
   * One entry of the History. Everything but the first four is null unless it is known and says
   * something about this kind.
   *
   * @param ended why a form was closed unsigned
   * @param emailProblem what went wrong with the email that brought the form
   * @param files how many
   * @param leftOut how many were missing of what the practice got
   * @param blocked how many of them nobody could open because of a virus
   * @param reminder which one
   * @param file its number
   * @param days how long a browser is remembered
   */
  public record Entry(
      UUID id,
      RequestEvent event,
      Instant at,
      SupportBy by,
      Status from,
      Status to,
      ClosedReason closedReason,
      EndReason ended,
      NotSent notSent,
      SupportRefusal refused,
      ReturnedWhy returned,
      FormEmailProblem emailProblem,
      LocalDate dayBefore,
      LocalDate dayAfter,
      Integer files,
      Integer leftOut,
      Integer blocked,
      Integer reminder,
      Integer file,
      Integer round,
      Integer days,
      Integer wrongTries) {}

  /** Never the name or the date of birth, because this can get into a log. */
  @Override
  public String toString() {
    return "SupportView " + request.id();
  }
}
