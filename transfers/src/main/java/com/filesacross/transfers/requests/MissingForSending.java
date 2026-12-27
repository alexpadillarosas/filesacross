package com.filesacross.transfers.requests;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Set;
import java.util.UUID;

/**
 * What Staff must still do before a Request can be sent, apart from what the gate asks of the
 * practice.
 */
public enum MissingForSending {
  /** Nobody recorded that the Patient is the person whom the details name. */
  PATIENT_CHECK,
  /** Somebody signed for the Patient, and nobody recorded who that is and why they may. */
  SIGNER_CHECK;

  /**
   * The one question whether Requests of a SigningPack can be sent. Whoever sends asks it in the
   * same transaction, while the pack is held. {@link RequestLifecycle} asks it too, so that nothing
   * can be sent without it.
   *
   * @return empty when nothing of this is missing. That doesn't mean that the pack is signed: only
   *     the status of a Request says so
   */
  public static Set<MissingForSending> of(Connection connection, UUID pack) throws SQLException {
    return PackRows.read(connection, pack).orElseThrow().missing();
  }
}
