package com.filesacross.transfers.requests;

import com.filesacross.core.files.FileKind;
import java.time.Instant;
import java.time.LocalDate;

/**
 * The Signed Form of one Request that somebody signed on paper (G-25). It says nothing about the
 * other Requests of the same SigningPack. Everything but the last two was typed by somebody of the
 * practice, and doesn't prove who signed.
 *
 * @param version that stands on the paper
 * @param kind of the scan
 * @param signedOn the day beside the signature
 * @param who signed
 * @param check of whoever signed for the Patient, or null when Staff haven't recorded one
 * @param isNamedLikePatient whether whoever signed for the Patient has the same name
 * @param wasSent whether its Request was ever sent, so that what was checked for that stays
 * @param at when somebody confirmed it
 * @param by who that was, or null when that person has no name
 */
public record PaperForm(
    int version,
    FileKind kind,
    LocalDate signedOn,
    WhoSigns who,
    SignerCheck check,
    boolean isNamedLikePatient,
    boolean wasSent,
    Instant at,
    String by) {

  /** Whoever signed for the Patient, or null when the Patient signed. */
  WhoSigns.SomeoneElse signer() {
    return who instanceof WhoSigns.SomeoneElse one ? one : null;
  }

  /** Never a name, because this can get into a log. */
  @Override
  public String toString() {
    return "PaperForm version " + version;
  }
}
