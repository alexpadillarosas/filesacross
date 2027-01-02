package com.filesacross.transfers.requests;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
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

  /** Never any of it, because this can get into a log. */
  @Override
  public String toString() {
    return "PatientContact";
  }

  /**
   * For one Request, because each can have a form of its own. Before anybody has signed, only the
   * Patient's own details are known.
   *
   * @throws IllegalStateException when somebody signed for the Patient and nothing says who that
   *     was. The Patient must not get what is meant for that person
   */
  public static PatientContact ofRequest(Connection connection, UUID request) throws SQLException {
    var found = ofAll(connection, List.of(request)).get(request);
    if (found == null) {
      throw new NoSuchElementException("There is no such Request");
    }
    if (found.contact() == null) {
      throw new IllegalStateException("Nothing says who signed for the Patient");
    }
    return found.contact();
  }

  /**
   * @param contact null when somebody signed for the Patient and nothing says who that was
   * @param isSigner whether it is somebody else than the Patient
   * @param isStillToSign whether somebody else was going to sign, and nobody has. Then these are
   *     the details of the Patient, who may not be the right one to hear of it
   */
  record Found(PatientContact contact, boolean isSigner, boolean isStillToSign) {}

  /**
   * The same for each of these Requests, in one question. As {@link SignedWith}: a form on paper is
   * for its own Request alone, and one on a screen for all the others of the SigningPack.
   */
  static Map<UUID, Found> ofAll(Connection connection, Collection<UUID> requests)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT r.id, p.patient_name, p.patient_email, p.patient_phone,
              p.someone_else_signs AND (f.request_id IS NOT NULL OR p.signed_at IS NOT NULL)
                OR s.pack_id IS NOT NULL AND f.request_id IS NULL,
              CASE WHEN f.request_id IS NULL THEN s.name ELSE f.signer_name END,
              CASE WHEN f.request_id IS NULL THEN s.email ELSE f.signer_email END,
              CASE WHEN f.request_id IS NULL THEN s.phone ELSE f.signer_phone END,
              p.someone_else_signs AND p.signed_at IS NULL AND s.pack_id IS NULL
                AND f.request_id IS NULL
            FROM transfers.request r JOIN transfers.signing_pack p ON p.id = r.pack_id
              LEFT JOIN transfers.signer s ON s.pack_id = p.id
              LEFT JOIN transfers.paper_form f ON f.request_id = r.id
            WHERE r.id = ANY (?)\
            """)) {
      question.setArray(1, connection.createArrayOf("uuid", requests.toArray()));
      try (var answer = question.executeQuery()) {
        var found = new HashMap<UUID, Found>();
        while (answer.next()) {
          var isSigner = answer.getBoolean(5);
          var first = isSigner ? 6 : 2;
          var name = answer.getString(first);
          found.put(
              answer.getObject(1, UUID.class),
              new Found(
                  name == null
                      ? null
                      : new PatientContact(
                          name, answer.getString(first + 1), answer.getString(first + 2)),
                  isSigner,
                  answer.getBoolean(9)));
        }
        return found;
      }
    }
  }
}
