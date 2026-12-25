package com.filesacross.transfers.requests;

import com.filesacross.core.names.Pasted;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.practices.PhoneNumber;
import com.filesacross.core.signin.EmailAddress;
import com.filesacross.transfers.directory.Directory;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * The Patient, exactly as the form says it that is signed. What only the practice may see, such as
 * the appointment, is never in here.
 *
 * @param previousName by which an Old Practice knows the Patient, or null
 * @param email or null when there is a phone number
 * @param phone as it is dialled within Australia, or null when there is an email address
 */
public record PatientDetails(
    String name,
    LocalDate dateOfBirth,
    String previousName,
    String email,
    String phone,
    boolean someoneElseSigns) {

  /** Nobody became older. */
  private static final int OLDEST = 130;

  /** Of an appointment. Anything else is a slip of the hand. */
  private static final int YEARS_AGO = 1;

  private static final int YEARS_AHEAD = 5;

  /** The same with the appointment, as somebody typed it. Each text can be null. */
  public record Typed(
      String name,
      String dateOfBirth,
      String previousName,
      String email,
      String phone,
      boolean someoneElseSigns,
      String appointment) {}

  /**
   * Either everything as it is saved, or everything that is wrong with it.
   *
   * @param appointment or null
   */
  record Checked(PatientDetails patient, LocalDate appointment, Set<WrongRequest> wrong) {}

  /**
   * @param entries the chosen Old Practices
   * @param today in the practice
   * @param mostEntries that one form may name
   * @param savedAppointment can stay, however long ago it is. Null for none
   */
  static Checked check(
      Connection connection,
      Typed typed,
      List<UUID> entries,
      LocalDate today,
      int mostEntries,
      LocalDate savedAppointment)
      throws SQLException {
    var wrong = new TreeSet<WrongRequest>();
    var name = TypedName.clean(typed.name());
    if (TypedName.isMissing(name)) {
      wrong.add(WrongRequest.NAME_MISSING);
    } else if (isTooLong(connection, name)) {
      wrong.add(WrongRequest.NAME_TOO_LONG);
    }
    var born = TypedDate.of(typed.dateOfBirth()).orElse(null);
    if (Pasted.isBlank(typed.dateOfBirth())) {
      wrong.add(WrongRequest.DATE_OF_BIRTH_MISSING);
    } else if (born == null || born.isBefore(today.minusYears(OLDEST))) {
      wrong.add(WrongRequest.DATE_OF_BIRTH_WRONG);
    } else if (born.isAfter(today)) {
      wrong.add(WrongRequest.DATE_OF_BIRTH_IN_FUTURE);
    }
    var previousName = TypedName.clean(typed.previousName());
    if (isTooLong(connection, previousName)) {
      wrong.add(WrongRequest.PREVIOUS_NAME_TOO_LONG);
    }
    var email = EmailAddress.of(typed.email()).map(EmailAddress::value).orElse(null);
    if (email == null && !Pasted.isBlank(typed.email())) {
      wrong.add(WrongRequest.EMAIL_WRONG);
    }
    var phone = PhoneNumber.of(typed.phone()).map(PhoneNumber::digits).orElse(null);
    if (phone == null && !Pasted.isBlank(typed.phone())) {
      wrong.add(WrongRequest.PHONE_WRONG);
    }
    if (Pasted.isBlank(typed.email()) && Pasted.isBlank(typed.phone())) {
      wrong.add(WrongRequest.CONTACT_MISSING);
    }
    if (entries.isEmpty()) {
      wrong.add(WrongRequest.OLD_PRACTICE_MISSING);
    }
    var different = new HashSet<>(entries).size();
    if (different < entries.size()) {
      wrong.add(WrongRequest.OLD_PRACTICE_TWICE);
    }
    if (different > mostEntries) {
      wrong.add(WrongRequest.TOO_MANY_OLD_PRACTICES);
    }
    var appointment = TypedDate.of(typed.appointment()).orElse(null);
    appointmentProblem(typed.appointment(), appointment, today, savedAppointment)
        .ifPresent(wrong::add);
    return wrong.isEmpty()
        ? new Checked(
            new PatientDetails(
                name,
                born,
                // Only signs, such as "-", say that there is none.
                TypedName.isMissing(previousName) ? null : previousName,
                email,
                phone,
                typed.someoneElseSigns()),
            appointment,
            wrong)
        : new Checked(null, null, wrong);
  }

  /** A single sign can stand for several words. */
  private static boolean isTooLong(Connection connection, String name) throws SQLException {
    return TypedName.isTooLong(name) || TypedName.isTooLong(Directory.wordsOf(connection, name));
  }

  /**
   * @param found what was typed, or null when it is no date
   * @param saved can stay, however long ago it is. Null for none
   */
  static Optional<WrongRequest> appointmentProblem(
      String typed, LocalDate found, LocalDate today, LocalDate saved) {
    if (found == null) {
      return Pasted.isBlank(typed) ? Optional.empty() : Optional.of(WrongRequest.APPOINTMENT_WRONG);
    }
    var isTooFar =
        found.isBefore(today.minusYears(YEARS_AGO)) || found.isAfter(today.plusYears(YEARS_AHEAD));
    return isTooFar && !found.equals(saved)
        ? Optional.of(WrongRequest.APPOINTMENT_TOO_FAR)
        : Optional.empty();
  }
}
