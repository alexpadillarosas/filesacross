package com.filesacross.transfers.filecheck;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

/**
 * Looks for a person in the text of PDFs that were found to be right before, page by page. It never
 * refuses anything. Whatever goes wrong here ends only this search, and then a person looks at the
 * file: a right one isn't refused because this program can't read it.
 */
final class PdfSearch {

  /**
   * @param pages of one PDF. With none, no PDF is opened for this
   * @param letters on one page, which are all in the memory at the same time
   * @param time for all PDFs of one file together
   */
  record Limits(int pages, int letters, Duration time) {}

  static {
    OwnFonts.use();
  }

  private final TextSearch search;
  private final Limits limits;

  /** Most bytes that PDFBox can keep in the folder of this program. */
  private final long room;

  private long nanosLeft;

  PdfSearch(Wanted wanted, Limits limits, long room) {
    this.search = new TextSearch(wanted);
    this.limits = limits;
    this.room = room;
    this.nanosLeft = limits.time().toNanos();
  }

  /** What was found before something went wrong counts. */
  Compared look(Path file) {
    if (limits.pages() == 0) {
      return Compared.NOT_FOUND;
    }
    var start = System.nanoTime();
    var pages = new Pages(start + nanosLeft);
    try (var document =
        Loader.loadPDF(file.toFile(), MemoryUsageSetting.setupTempFileOnly(room).streamCache)) {
      pages.writeText(document, pages.page);
      return pages.hasLetters ? Compared.NOT_FOUND : Compared.NOT_READABLE;
    } catch (FoundException _) {
      return Compared.MATCHED;
    } catch (IOException | RuntimeException | StackOverflowError | OutOfMemoryError _) {
      // Nobody knows what stands on the rest of its pages.
      return Compared.NOT_FOUND;
    } finally {
      nanosLeft = Math.max(0, nanosLeft - (System.nanoTime() - start));
    }
  }

  /** Not exceptions for the disk, because PDFBox goes on after some of those. */
  private static final class FoundException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    FoundException() {
      super(null, null, false, false);
    }
  }

  private static final class EnoughException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    EnoughException() {
      super(null, null, false, false);
    }
  }

  private final class Pages extends PDFTextStripper {

    private final StringWriter page = new StringWriter();
    private final long end;
    private int seen;
    private int letters;
    private boolean hasLetters;

    Pages(long end) {
      this.end = end;
    }

    @Override
    public void processPage(PDPage one) throws IOException {
      if (++seen > limits.pages()) {
        throw new EnoughException();
      }
      checkTime();
      letters = 0;
      super.processPage(one);
      var text = page.toString();
      page.getBuffer().setLength(0);
      page.getBuffer().trimToSize();
      hasLetters |= TextSearch.hasLetters(text);
      if (search.canFind() && search.isIn(text)) {
        throw new FoundException();
      }
    }

    @Override
    protected void processTextPosition(TextPosition text) {
      // One sign of a font can stand for very many letters.
      letters += Math.max(1, text.getUnicode() == null ? 0 : text.getUnicode().length());
      if (letters > limits.letters()) {
        throw new EnoughException();
      }
      checkTime();
      super.processTextPosition(text);
    }

    @Override
    protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
      checkTime();
      super.processOperator(operator, operands);
    }

    private void checkTime() {
      if (System.nanoTime() - end > 0) {
        throw new EnoughException();
      }
    }
  }
}
