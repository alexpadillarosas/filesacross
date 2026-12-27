package com.filesacross.transfers.requests;

import java.time.Instant;
import java.util.UUID;

/**
 * That Staff compared the details of a Patient with something. It holds no number, no copy and no
 * words of anybody.
 *
 * @param version goes up with each change, so that an older page is noticed
 * @param by whoever recorded it
 * @param byName as it is now, or null when there is none
 * @param at when it was recorded
 */
public record PatientCheck(
    int version,
    PatientCheckState state,
    PatientCheckKind kind,
    UUID by,
    String byName,
    Instant at) {

  boolean counts() {
    return state == PatientCheckState.RECORDED;
  }
}
