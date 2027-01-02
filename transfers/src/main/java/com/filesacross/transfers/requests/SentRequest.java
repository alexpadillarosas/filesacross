package com.filesacross.transfers.requests;

import java.time.Instant;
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
   * @param form null when it can't be read now
   * @param asked what is still missing, or null when it is only asked for the Record
   */
  public record Shown(
      String software, PatientDetails patient, WhoSigns who, Form form, Asked asked) {}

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
}
