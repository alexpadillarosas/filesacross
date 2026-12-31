package com.filesacross.server.testing;

import com.filesacross.core.details.AustralianState;
import com.filesacross.core.gate.SigningDevice;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.directory.DirectoryEntry;
import com.filesacross.transfers.requests.Authority;
import com.filesacross.transfers.requests.FormFacts;
import com.filesacross.transfers.requests.FormText;
import com.filesacross.transfers.requests.FormWords;
import com.filesacross.transfers.requests.GivenSignature;
import com.filesacross.transfers.requests.PatientDetails;
import com.filesacross.transfers.requests.SigningMethod;
import com.filesacross.transfers.requests.WhoSigns;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

/**
 * A Signed Form as the server writes it, for the rows of {@link TwoPractices}, which nobody signed:
 * by a parent, as those rows say. The server lets nobody else write one, so this reaches into it.
 */
final class WrittenForm {

  private WrittenForm() {}

  static byte[] of(Practice practice) {
    var entry =
        new DirectoryEntry(
            practice.directoryEntry(),
            "Shared Invention " + practice.directoryEntry(),
            "Invented Town",
            AustralianState.NSW,
            "0255501001",
            "https://listing.example/shared",
            null,
            null,
            false);
    var patient =
        new PatientDetails(
            "Invented Patient " + practice.signingPack(),
            LocalDate.of(1961, 4, 23),
            null,
            practice.signingPack() + "@patient.example",
            null,
            true);
    var signer =
        new WhoSigns.SomeoneElse(
            "Invented Signer " + practice.signingPack(),
            practice.signingPack() + "@signer.example",
            null,
            Authority.PARENT,
            null);
    var text =
        new FormWords()
            .with(
                new FormFacts(
                    patient, practice.name(), "0255509999", List.of(entry), signer, false));
    var signature =
        new GivenSignature(
            WhoSigns.Typed.NOTHING,
            text.fingerprint(),
            true,
            SigningMethod.TYPED,
            null,
            signer.name(),
            true);
    try {
      var write =
          Class.forName(FormText.class.getPackageName() + ".SignedFormFile")
              .getDeclaredMethod(
                  "of",
                  FormText.class,
                  WhoSigns.class,
                  GivenSignature.class,
                  SigningDevice.class,
                  UUID.class,
                  Instant.class,
                  ZoneId.class);
      write.setAccessible(true);
      return (byte[])
          write.invoke(
              null,
              text,
              signer,
              signature,
              SigningDevice.TABLET,
              practice.signingPack(),
              Instant.parse("2026-12-24T01:00:00Z"),
              ZoneId.of("Australia/Sydney"));
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }
}
