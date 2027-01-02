package com.filesacross.transfers.requests;

import com.filesacross.core.files.FileKind;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * What an Old Practice sees of a Request that it has open. It never says or hints that the Patient
 * asks others, too: nothing here counts anything, and no ID of the signature is in it.
 *
 * @param practiceName who asks for the Record
 * @param practicePhone as people write it
 * @param answer what somebody answered and still counts, or null. Never with the reason
 * @param possible what can be answered now
 * @param reminder null when nobody can choose a day for a reminder. Never what the practice does
 *     with reminders
 * @param isUsbRefused whether the practice asks for no USB sticks
 * @param shown null when what is stored isn't what was signed, when we can't read it, or when
 *     nothing says who signed. Then nothing shows that the Patient agreed, so nobody hears who it
 *     is
 */
public record SentRequest(
    String reference,
    boolean isUrgent,
    String practiceName,
    String practicePhone,
    AnswerKind answer,
    List<AnswerKind> possible,
    ReminderChoice reminder,
    boolean isUsbRefused,
    Shown shown) {

  /**
   * @param software the program of the practice that asks, as it wrote that itself, or null
   * @param patient with a phone number as people write it
   * @param who signed, also with such a number
   * @param form null when it can't be read now, or is on paper
   * @param asked what is still missing, or null when it is only asked for the Record
   * @param replace which files must be sent again, or null
   * @param paper null unless it was signed on paper
   */
  public record Shown(
      String software,
      PatientDetails patient,
      WhoSigns who,
      Form form,
      Asked asked,
      Replace replace,
      Paper paper) {}

  /**
   * Files that the practice blocked. Never why it thinks so, or what it said about one.
   *
   * @param deletedOn the day on which the last of them is deleted, by the calendar of the practice,
   *     or null when all of them are gone
   */
  public record Replace(List<ToReplace> files, LocalDate deletedOn) {}

  /**
   * @param day on which it was sent, by the same calendar
   * @param name as its sender wrote it, or null when this link went to another mailbox than the one
   *     that it came from, or when the file is gone. It can name another patient
   */
  public record ToReplace(int number, LocalDate day, String name) {

    /** Never the name, because this can get into a log. */
    @Override
    public String toString() {
      return "File " + number + " of " + day;
    }
  }

  /**
   * What somebody of the practice wrote. It can name the Patient, so it is nowhere but on the page
   * after a code. It never says who wrote it, or what came before.
   */
  public record Asked(String message, Instant at) {

    /** Never the message, because this can get into a log. */
    @Override
    public String toString() {
      return "Asked at " + at;
    }
  }

  /**
   * @param oldPractice whose copy it is, by the name that was signed
   * @param isPrintable whether the PDF can show every letter. Otherwise it has a box for some
   * @param sameAs the name in the Directory now, when FilesAcross found that this is the same Old
   *     Practice under another name, or null
   */
  public record Form(FormCopy copy, String oldPractice, boolean isPrintable, String sameAs) {}

  /**
   * A form that somebody signed on paper. Only {@link SentRequests#scan} reads it, so nobody knows
   * here whether what is stored is still right.
   *
   * @param oldPractice by the name that is on the paper
   * @param signedOn the day beside the signature, as somebody of the practice typed it
   * @param size in bytes
   * @param sameAs as for a {@link Form}
   */
  public record Paper(
      String oldPractice, LocalDate signedOn, FileKind kind, int size, String sameAs) {}
}
