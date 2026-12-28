package com.filesacross.transfers.pdf;

import com.filesacross.transfers.requests.DrawnSignature;
import com.filesacross.transfers.requests.FormCopy;
import com.filesacross.transfers.requests.FormCopy.Detail;
import com.filesacross.transfers.requests.FormCopy.Drawing;
import com.filesacross.transfers.requests.FormCopy.Heading;
import com.filesacross.transfers.requests.FormCopy.Paragraph;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.GregorianCalendar;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDMarkInfo;
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDMarkedContentReference;
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDStructureElement;
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDStructureTreeRoot;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.interactive.viewerpreferences.PDViewerPreferences;
import org.apache.pdfbox.util.Matrix;

/**
 * The copy of a Signed Form for one Old Practice, to print or to file: black on white, with tags
 * for programs that read aloud. It is made from {@link FormCopy} alone, so it can't hold anything
 * about another Old Practice.
 *
 * <p>The same copy always gives the same bytes. Its dates and its number come from the signature
 * and the Reference, and never from the clock.
 */
public final class SignedFormPdf implements AutoCloseable {

  private static final String TITLE = "Signed form";
  private static final String HEADING = "Copy of the signed form for ";
  private static final String REFERENCE = "Reference";
  private static final String MISSING_LETTERS =
      "Some letters in this copy can't be printed. An empty box stands in the place of each one."
          + " The page where this copy was downloaded may show them. Otherwise, phone the practice that"
          + " asks.";
  private static final String PAGE = "Page ";
  private static final String SIGNATURE = "The drawn signature";

  // In points, of which an inch has 72.
  private static final float MARGIN = 56;
  private static final float LEFT = MARGIN;
  private static final float WIDTH = PDRectangle.A4.getWidth() - 2 * MARGIN;
  private static final float BOTTOM = MARGIN + 14;
  private static final float LABELS = 140;
  private static final float TEXT = 10.5f;
  private static final float H1 = 18;
  private static final float H2 = 13.5f;
  private static final float SMALL = 9;

  /** From one line to the next, for each point of the size. Letters of every alphabet fit. */
  private static final float LEADING = 1.5f;

  /** A heading that is longer goes on on the next page. */
  private static final float LONGEST_TOGETHER = 300;

  private static final float DRAWING_WIDTH = 260;
  private static final float SCALE = DRAWING_WIDTH / DrawnSignature.WIDTH;
  private static final float DRAWING_HEIGHT = SCALE * DrawnSignature.HEIGHT;

  private final PDDocument document = new PDDocument();
  private final Map<Alphabet, PDType0Font> fonts = new EnumMap<>(Alphabet.class);
  private final PDStructureTreeRoot tree = new PDStructureTreeRoot();
  private final PDStructureElement whole = new PDStructureElement("Document", tree);

  /** For each page, the element of each marked part, by its number. */
  private final COSArray marks = new COSArray();

  private PDPage page;
  private PDPageContentStream content;
  private COSArray marksOfPage;

  /** Where the next line begins, from the bottom of the page. */
  private float top;

  private SignedFormPdf() {}

  /** Whether every letter has a font. Otherwise the copy says so, and what to do. */
  public static boolean hasEveryLetter(FormCopy copy, String oldPractice) {
    return Stream.concat(
            Stream.of(oldPractice), copy.lines().stream().flatMap(SignedFormPdf::textsOf))
        .allMatch(Letters::canPrint);
  }

  private static Stream<String> textsOf(FormCopy.Line line) {
    return switch (line) {
      case Heading(var text) -> Stream.of(text);
      case Paragraph(var text) -> Stream.of(text);
      case Detail(var label, var value) -> Stream.of(label, value);
      case Drawing _ -> Stream.empty();
    };
  }

  /**
   * @param reference of the Request of this Old Practice
   * @param oldPractice its name
   */
  public static byte[] of(FormCopy copy, String reference, String oldPractice) {
    try (var pdf = new SignedFormPdf()) {
      pdf.begin(copy, reference);
      pdf.heading("H1", HEADING + oldPractice, H1);
      pdf.detail(new Detail(REFERENCE, reference));
      if (!hasEveryLetter(copy, oldPractice)) {
        pdf.paragraph(MISSING_LETTERS);
      }
      for (var line : copy.lines()) {
        switch (line) {
          case Heading(var text) -> pdf.heading("H2", text, H2);
          case Paragraph(var text) -> pdf.paragraph(text);
          case Detail detail -> pdf.detail(detail);
          case Drawing(var signature) -> pdf.drawing(signature);
        }
      }
      return pdf.finish();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Override
  public void close() throws IOException {
    // Its fonts, too.
    document.close();
  }

  private void begin(FormCopy copy, String reference) throws IOException {
    var about = new PDDocumentInformation();
    about.setTitle(TITLE);
    about.setCreationDate(GregorianCalendar.from(copy.signedAt().atZone(ZoneOffset.UTC)));
    document.setDocumentInformation(about);
    document.setDocumentId(numberOf(reference + " " + copy.signedAt()));
    var catalog = document.getDocumentCatalog();
    catalog.setLanguage("en-AU");
    var tagged = new PDMarkInfo();
    tagged.setMarked(true);
    catalog.setMarkInfo(tagged);
    catalog.setStructureTreeRoot(tree);
    var preferences = new PDViewerPreferences(new COSDictionary());
    preferences.setDisplayDocTitle(true);
    catalog.setViewerPreferences(preferences);
    tree.appendKid(whole);
    newPage();
  }

  private static long numberOf(String text) {
    try {
      var hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
      return ByteBuffer.wrap(hash).getLong();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e); // every Java has it
    }
  }

  private byte[] finish() throws IOException {
    endPage();
    var parents = new COSDictionary();
    parents.setItem(COSName.NUMS, marks);
    tree.getCOSObject().setItem(COSName.PARENT_TREE, parents);
    tree.setParentTreeNextKey(document.getNumberOfPages());
    var bytes = new ByteArrayOutputStream();
    document.save(bytes);
    return bytes.toByteArray();
  }

  // Pages

  private void newPage() throws IOException {
    var number = document.getNumberOfPages();
    page = new PDPage(PDRectangle.A4);
    page.setStructParents(number);
    document.addPage(page);
    content = new PDPageContentStream(document, page);
    marksOfPage = new COSArray();
    marks.add(COSInteger.get(number));
    marks.add(marksOfPage);
    top = PDRectangle.A4.getHeight() - MARGIN;
  }

  /** Its number counts pages, and says nothing about how many there are. */
  private void endPage() throws IOException {
    content.beginMarkedContent(COSName.ARTIFACT);
    for (var line :
        Letters.lines(PAGE + document.getNumberOfPages(), false, inUnits(WIDTH, SMALL))) {
      write(line, LEFT, MARGIN - SMALL, SMALL);
    }
    content.endMarkedContent();
    content.close();
  }

  private static float inUnits(float points, float size) {
    return points / size * Alphabet.UNIT;
  }

  private boolean hasRoom(float height) {
    return top - height >= BOTTOM;
  }

  private void makeRoom(float height) throws IOException {
    if (!hasRoom(height)) {
      endPage();
      newPage();
    }
  }

  /** What follows on this page belongs to this element, for programs that read aloud. */
  private void beginPart(PDStructureElement element, String tag) throws IOException {
    var number = marksOfPage.size();
    var part = new PDMarkedContentReference();
    part.setPage(page);
    part.setMCID(number);
    element.appendKid(part);
    marksOfPage.add(element);
    content.beginMarkedContent(COSName.getPDFName(tag), number);
  }

  private PDStructureElement element(String tag) {
    var element = new PDStructureElement(tag, whole);
    whole.appendKid(element);
    return element;
  }

  // What stands on them

  private void heading(String tag, String text, float size) throws IOException {
    var lines = Letters.lines(text, false, inUnits(WIDTH, size));
    if (top < PDRectangle.A4.getHeight() - MARGIN) {
      top -= size;
    }
    // Never alone at the end of a page. A very long one can't stay together.
    makeRoom(Math.min(lines.size() * size * LEADING, LONGEST_TOGETHER) + 3 * TEXT * LEADING);
    block(tag, lines, LEFT, size);
    top -= size / 3;
  }

  private void paragraph(String text) throws IOException {
    block("P", Letters.lines(text, false, inUnits(WIDTH, TEXT)), LEFT, TEXT);
    top -= TEXT / 2;
  }

  /** The value stands beside its label, or below one that is too long for that. */
  private void detail(Detail detail) throws IOException {
    var labels = Letters.lines(detail.label(), false, inUnits(LABELS - TEXT, TEXT));
    var isBeside = labels.size() == 1;
    if (!isBeside) {
      labels = Letters.lines(detail.label(), false, inUnits(WIDTH, TEXT));
    }
    var values =
        Letters.lines(detail.value(), true, inUnits(isBeside ? WIDTH - LABELS : WIDTH, TEXT));
    var element = element("P");
    makeRoom(2 * TEXT * LEADING);
    if (isBeside) {
      beginPart(element, "P");
      write(labels.getFirst(), LEFT, top - TEXT, TEXT);
      content.endMarkedContent();
      block(element, "P", values, LEFT + LABELS, TEXT);
      if (values.isEmpty()) {
        // Or the next line would be written over the label.
        top -= TEXT * LEADING;
      }
    } else {
      block(element, "P", labels, LEFT, TEXT);
      block(element, "P", values, LEFT, TEXT);
    }
    top -= TEXT / 3;
  }

  private void block(String tag, List<Letters.Line> lines, float x, float size) throws IOException {
    block(element(tag), tag, lines, x, size);
  }

  /** It can go on on the next page. */
  private void block(
      PDStructureElement element, String tag, List<Letters.Line> lines, float x, float size)
      throws IOException {
    var isBegun = false;
    for (var line : lines) {
      if (!hasRoom(size * LEADING)) {
        if (isBegun) {
          content.endMarkedContent();
          isBegun = false;
        }
        endPage();
        newPage();
      }
      if (!isBegun) {
        beginPart(element, tag);
        isBegun = true;
      }
      write(line, x, top - size, size);
      top -= size * LEADING;
    }
    if (isBegun) {
      content.endMarkedContent();
    }
  }

  private void drawing(DrawnSignature signature) throws IOException {
    makeRoom(DRAWING_HEIGHT + TEXT);
    var bottom = top - DRAWING_HEIGHT;
    var element = element("Figure");
    element.setAlternateDescription(SIGNATURE);
    beginPart(element, "Figure");
    content.setLineWidth(0.5f);
    content.addRect(LEFT, bottom, DRAWING_WIDTH, DRAWING_HEIGHT);
    content.stroke();
    content.setLineWidth(6 * SCALE);
    // Round ends, or a dot would be nothing.
    content.setLineCapStyle(1);
    content.setLineJoinStyle(1);
    for (var stroke : signature.strokes()) {
      content.moveTo(LEFT + SCALE * stroke.get(0), top - SCALE * stroke.get(1));
      for (var place = stroke.size() == 2 ? 0 : 2; place < stroke.size(); place += 2) {
        content.lineTo(LEFT + SCALE * stroke.get(place), top - SCALE * stroke.get(place + 1));
      }
      content.stroke();
    }
    content.endMarkedContent();
    top = bottom - TEXT;
  }

  // Letters

  /**
   * PDFBox takes only letters, and not the glyphs that they become. So the commands for those are
   * written here: only numbers get into them, and the text itself as digits.
   *
   * @param y of the line that the letters stand on
   */
  @SuppressWarnings("deprecation")
  private void write(Letters.Line line, float x, float y, float size) throws IOException {
    if (!line.isPlain()) {
      // What the glyphs stand for, for whoever copies the text or has it read aloud.
      content.appendRawCommands(
          "/Span <</ActualText <FEFF"
              + HexFormat.of().formatHex(line.text().getBytes(StandardCharsets.UTF_16BE))
              + ">>> BDC\n");
    }
    content.beginText();
    var start = x;
    for (var run : line.runs()) {
      var font = fontOf(run.alphabet());
      font.addGlyphsToSubset(new HashSet<>(run.glyphs()));
      content.setFont(font, size);
      for (var from = 0; from < run.glyphs().size(); ) {
        // As many as stand at the same height.
        var to = from + 1;
        while (to < run.glyphs().size() && run.y(to) == run.y(from)) {
          to++;
        }
        content.setTextMatrix(
            Matrix.getTranslateInstance(
                start + run.x(from) * size / Alphabet.UNIT,
                y + run.y(from) * size / Alphabet.UNIT));
        content.appendRawCommands(glyphs(font, run, from, to));
        from = to;
      }
      start += run.width() * size / Alphabet.UNIT;
    }
    content.endText();
    if (!line.isPlain()) {
      content.endMarkedContent();
    }
  }

  private static String glyphs(PDType0Font font, Letters.Run run, int from, int to)
      throws IOException {
    var command = new StringBuilder("[<");
    for (var glyph = from; glyph < to; glyph++) {
      var number = run.glyphs().get(glyph);
      command.append(HexFormat.of().withUpperCase().formatHex(font.encodeGlyphId(number)));
      if (glyph + 1 < to) {
        // A reader goes on by the width of the glyph, which isn't always where the next one stands.
        var more = run.x(glyph) + font.getWidth(number) - run.x(glyph + 1);
        if (Math.round(more) != 0) {
          command.append("> ").append(Math.round(more)).append(" <");
        }
      }
    }
    return command.append(">] TJ\n").toString();
  }

  private PDType0Font fontOf(Alphabet alphabet) throws IOException {
    var font = fonts.get(alphabet);
    if (font == null) {
      font =
          PDType0Font.load(document, new RandomAccessReadBuffer(alphabet.content()), true, false);
      fonts.put(alphabet, font);
    }
    return font;
  }
}
