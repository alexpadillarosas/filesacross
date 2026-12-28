package com.filesacross.transfers.requests;

import java.time.Instant;
import java.util.List;

/**
 * What one Old Practice gets of a Signed Form: everything that was signed, word for word, with only
 * the paragraph that is about this Old Practice. {@link SignedFormReader} makes it, so nothing that
 * is made from it, such as the page or the PDF, can say or hint that there were others.
 *
 * @param lines in the order of the form
 * @param signedAt as the form says it
 */
public record FormCopy(List<Line> lines, Instant signedAt) {

  public sealed interface Line {}

  public record Heading(String text) implements Line {}

  public record Paragraph(String text) implements Line {}

  /** A detail with its name. */
  public record Detail(String label, String value) implements Line {}

  public record Drawing(DrawnSignature signature) implements Line {}
}
