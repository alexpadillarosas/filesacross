package com.filesacross.transfers.requests;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/**
 * Where a message goes that is meant for the Patient. This is the one place that decides it
 * (FR-24): when somebody else signed, it goes to that person.
 *
 * @param name whose contact details these are
 * @param email or null when there is a phone number
 * @param phone or null when there is an email address
 */
public record PatientContact(String name, String email, String phone) {

  /**
   * Before anybody has signed, only the Patient's own details are known.
   *
   * @throws IllegalStateException when somebody signed for the Patient and nothing says who that
   *     was. The Patient must not get what is meant for that person
   */
  public static PatientContact of(Connection connection, UUID pack) throws SQLException {
    var found = PackRows.read(connection, pack).orElseThrow();
    var signer = found.signer();
    if (signer != null) {
      return new PatientContact(signer.name(), signer.email(), signer.phone());
    }
    if (found.isSigned() && found.patient().someoneElseSigns()) {
      throw new IllegalStateException("Nothing says who signed for the Patient");
    }
    var patient = found.patient();
    return new PatientContact(patient.name(), patient.email(), patient.phone());
  }
}
