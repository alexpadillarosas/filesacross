package com.filesacross.transfers.requests;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * Every word that somebody sees who signs, with the facts filled in. The screen shows exactly this,
 * and the signed file holds exactly this.
 *
 * @param words the version of the words
 * @param name of the Patient, to be shown large with the next one
 * @param born as people write it
 * @param details each with its name
 * @param who signs or helps, or null when the Patient signs without help
 * @param oldPractices one whole paragraph for each, which names no other one, so that it can be
 *     copied alone
 * @param know what is the same whoever is asked
 * @param question before the signature, with the answer that is needed
 * @param agreement what the signature says. The same for one Old Practice and for several
 * @param ownSignature what is ticked beside a typed name
 */
public record FormText(
    int words,
    String name,
    String born,
    String intro,
    String detailsHeading,
    List<Detail> details,
    WhoPart who,
    String agreeHeading,
    List<Paragraph> oldPractices,
    String knowHeading,
    List<String> know,
    String question,
    String yes,
    String agreement,
    String ownSignature) {

  public record Detail(String label, String value) {}

  /**
   * Whoever isn't the Patient.
   *
   * @param text the whole sentence that says who signs, and for whom
   */
  public record WhoPart(String heading, List<Detail> details, String text) {}

  /**
   * @param entry of the Directory, or the ID of an Old Practice that somebody typed: see {@link
   *     NamedPractice}
   */
  public record Paragraph(UUID entry, String text) {}

  /**
   * Another one for any other text, so that nobody signs what they haven't seen: not after a
   * correction, and not when a new release has other words while the form is open.
   */
  public String fingerprint() {
    var all = new ArrayList<>(List.of(Integer.toString(words), name, born, intro, detailsHeading));
    details.forEach(detail -> all.addAll(List.of(detail.label(), detail.value())));
    if (who != null) {
      all.add(who.heading());
      who.details().forEach(detail -> all.addAll(List.of(detail.label(), detail.value())));
      all.add(who.text());
    }
    all.add(agreeHeading);
    oldPractices.forEach(one -> all.addAll(List.of(one.entry().toString(), one.text())));
    all.add(knowHeading);
    all.addAll(know);
    all.addAll(List.of(question, yes, agreement, ownSignature));
    return fingerprintOf(all);
  }

  static String fingerprintOf(List<String> all) {
    var bytes = new ByteArrayOutputStream();
    try {
      for (var text : all) {
        // With its length, so that no text can end inside another one.
        var content = text.getBytes(StandardCharsets.UTF_8);
        bytes.write((content.length + ":").getBytes(StandardCharsets.UTF_8));
        bytes.write(content);
      }
      return HexFormat.of()
          .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e); // every Java has it
    }
  }
}
