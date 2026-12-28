package com.filesacross.transfers.pdf;

import com.filesacross.transfers.requests.FormCopy;
import com.filesacross.transfers.requests.FormCopy.Paragraph;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Instant;
import java.util.List;

/**
 * Whatever needs the fonts, in one place. On a server without fontconfig, Java can use none, and
 * then each of these fails, also with an {@link Error} and not only with an exception. Whoever
 * calls them must be ready for that.
 */
@ApplicationScoped
public class SignedFormPrinter {

  /** One letter of each alphabet. */
  private static final String LETTERS = "Zoë م ד अ ก";

  /** Whether every letter has a font. Otherwise the copy says so. */
  public boolean hasEveryLetter(FormCopy copy, String oldPractice) {
    return SignedFormPdf.hasEveryLetter(copy, oldPractice);
  }

  /**
   * @param reference of the Request of this Old Practice
   * @param oldPractice its name
   */
  public byte[] print(FormCopy copy, String reference, String oldPractice) {
    return SignedFormPdf.of(copy, reference, oldPractice);
  }

  /** Makes a PDF for nobody, with every font. Fails when nobody could have one. */
  public void prepare() {
    var copy = new FormCopy(List.of(new Paragraph(LETTERS)), Instant.EPOCH);
    if (!hasEveryLetter(copy, "")) {
      throw new IllegalStateException("A letter has no font");
    }
    print(copy, "", "");
  }
}
