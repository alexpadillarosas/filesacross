package com.filesacross.transfers.requests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.filesacross.transfers.pdf.SignedFormPdf;
import com.filesacross.transfers.requests.FormCopy.Detail;
import com.filesacross.transfers.requests.FormCopy.Drawing;
import com.filesacross.transfers.requests.FormCopy.Heading;
import com.filesacross.transfers.requests.FormCopy.Paragraph;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSNumber;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDStructureElement;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.pdfbox.util.Matrix;
import org.apache.pdfbox.util.Vector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The PDF of a Signed Form for one Old Practice, read again by a program that didn't make it. */
class SignedFormPdfTest {

  private static final String REFERENCE = "7KQ-4TX";
  private static final String PRACTICE = "Possum Creek \"Family\" Practice";
  private static final Instant SIGNED_AT = Instant.parse("2026-12-26T03:04:05.678Z");
  private static final String BOX_SENTENCE = "Some letters in this copy can't be printed.";

  /** Half a point less than it is, for the rounding. */
  private static final float MARGIN = 55.5f;

  private static FormCopy copy(String form) {
    return SignedFormReader.copyFor(
            form.getBytes(StandardCharsets.UTF_8),
            SignedFormReaderTest.PACK,
            SignedFormReaderTest.OWN)
        .orElseThrow();
  }

  private static byte[] pdf(FormCopy copy) {
    return SignedFormPdf.of(copy, REFERENCE, PRACTICE);
  }

  private static byte[] pdf(FormCopy.Line... lines) {
    return pdf(new FormCopy(List.of(lines), SIGNED_AT));
  }

  private static String text(byte[] pdf) throws IOException {
    try (var document = Loader.loadPDF(pdf)) {
      return new PDFTextStripper().getText(document).replaceAll("\\s+", " ");
    }
  }

  private static List<String> forms() {
    return SignedFormReaderTest.forms().toList();
  }

  /** The oldest file has no others in it. */
  private static List<String> formsWithOthers() {
    return forms().stream().filter(name -> !name.equals("1-patient-drawn")).toList();
  }

  @ParameterizedTest
  @MethodSource("forms")
  void everyWordOfTheCopyIsInIt(String name) throws IOException {
    var copy = copy(SignedFormReaderTest.form(name));
    var text = text(pdf(copy)).replaceAll(" Page \\d+ ", " ");
    assertThat(text)
        .startsWith("Copy of the signed form for " + PRACTICE + " Reference " + REFERENCE + " ")
        .doesNotContain(BOX_SENTENCE);
    var from = 0;
    for (var line : copy.lines()) {
      var words =
          switch (line) {
            case Heading(var words1) -> words1;
            case Paragraph(var words1) -> words1;
            case Detail(var label, var value) -> label + " " + value;
            case Drawing _ -> "";
          };
      var at = text.indexOf(words, from);
      assertThat(at).as(words).isNotNegative();
      from = at + words.length();
    }
  }

  /** With the others in the file, and with a file in which they never were. */
  @ParameterizedTest
  @MethodSource("formsWithOthers")
  void theOthersChangeNotOneByte(String name) {
    var form = SignedFormReaderTest.form(name);
    var alone =
        form.lines()
            .filter(line -> !line.contains("data-old-practice") || line.contains("0000000a"))
            .reduce("", (before, line) -> before + line + "\n");
    assertThat(alone).doesNotContain("Riverside", "Wattle");
    assertThat(form).contains("Riverside", "Wattle");
    assertThat(pdf(copy(form))).isEqualTo(pdf(copy(alone)));
  }

  @Test
  void theSameCopyIsAlwaysTheSameFile() throws IOException {
    var copy = copy(SignedFormReaderTest.form("2-parent"));
    var pdf = pdf(copy);
    assertThat(pdf(copy)).isEqualTo(pdf);
    try (var document = Loader.loadPDF(pdf);
        var other = Loader.loadPDF(SignedFormPdf.of(copy, "7KQ-4TY", PRACTICE))) {
      assertThat(document.getDocument().getDocumentID())
          .isNotEqualTo(other.getDocument().getDocumentID());
    }
  }

  @Test
  void itsPropertiesSayNothingAboutAnybody() throws IOException {
    try (var document = Loader.loadPDF(pdf(copy(SignedFormReaderTest.form("2-parent"))))) {
      var about = document.getDocumentInformation();
      assertThat(about.getMetadataKeys()).containsExactlyInAnyOrder("Title", "CreationDate");
      assertThat(about.getTitle()).isEqualTo("Signed form");
      // Without the thousandths, which a PDF doesn't have.
      assertThat(about.getCreationDate().toInstant())
          .isEqualTo(Instant.parse("2026-12-26T03:04:05Z"));
      assertThat(document.getDocumentCatalog().getMetadata()).isNull();
      assertThat(document.getDocumentCatalog().getNames()).isNull();
      assertThat(document.getDocumentCatalog().getAcroForm()).isNull();
      assertThat(document.isEncrypted()).isFalse();
    }
  }

  @Test
  void itIsBlackOnWhiteWithoutPictures() throws IOException {
    try (var document = Loader.loadPDF(pdf(copy(SignedFormReaderTest.form("2-patient-drawn"))))) {
      for (var page : document.getPages()) {
        assertThat(page.getResources().getXObjectNames()).isEmpty();
        assertThat(page.getAnnotations()).isEmpty();
      }
      // Without a command for a colour, everything is black.
      assertThat(commands(document))
          .doesNotContain("g", "G", "rg", "RG", "k", "K", "cs", "CS", "sc", "SC", "scn", "SCN")
          .doesNotContain("gs", "sh", "Do", "BI");
    }
  }

  private static Set<String> commands(PDDocument document) throws IOException {
    var commands = new TreeSet<String>();
    for (var page : document.getPages()) {
      for (var token : new PDFStreamParser(page).parse()) {
        if (token instanceof Operator command) {
          commands.add(command.getName());
        }
      }
    }
    return commands;
  }

  @Test
  void programsThatReadAloudFindItsParts() throws IOException {
    try (var document = Loader.loadPDF(pdf(copy(SignedFormReaderTest.form("2-patient-drawn"))))) {
      var catalog = document.getDocumentCatalog();
      assertThat(catalog.getLanguage()).isEqualTo("en-AU");
      assertThat(catalog.getMarkInfo().isMarked()).isTrue();
      assertThat(catalog.getViewerPreferences().displayDocTitle()).isTrue();
      var whole = (PDStructureElement) catalog.getStructureTreeRoot().getKids().getFirst();
      var tags = new ArrayList<String>();
      for (var kid : whole.getKids()) {
        var element = (PDStructureElement) kid;
        tags.add(element.getStructureType());
        assertThat(element.getKids()).isNotEmpty();
        if (element.getStructureType().equals("Figure")) {
          assertThat(element.getAlternateDescription()).isEqualTo("The drawn signature");
        }
      }
      assertThat(tags).startsWith("H1", "P", "P", "H2").contains("Figure");
      assertThat(tags.stream().filter("H2"::equals)).hasSize(4);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "محمد عبد الله",
        "דוד בן־גוריון",
        "अनीता क्षत्रिय",
        "สมชาย ใจดี",
        "Zoe\u0301 Example"
      })
  void aNameInAnotherAlphabetCanBeCopiedAsItWasTyped(String name) throws IOException {
    var pdf = pdf(new Detail("Name", name));
    assertThat(text(pdf)).doesNotContain(BOX_SENTENCE);
    assertThat(realTexts(pdf)).contains(name);
  }

  /** What the letters stand for, where the file says it beside them. */
  private static List<String> realTexts(byte[] pdf) throws IOException {
    var texts = new ArrayList<String>();
    try (var document = Loader.loadPDF(pdf)) {
      for (var page : document.getPages()) {
        for (var token : new PDFStreamParser(page).parse()) {
          if (token instanceof COSDictionary marks
              && marks.getDictionaryObject(COSName.ACTUAL_TEXT) instanceof COSString text) {
            texts.add(text.getString());
          }
        }
      }
    }
    return texts;
  }

  @Test
  void aLetterWithoutAFontIsABoxAndTheCopySaysSo() throws IOException {
    var copy = new FormCopy(List.of(new Detail("Name", "王小明 Wang")), SIGNED_AT);
    assertThat(SignedFormPdf.hasEveryLetter(copy, PRACTICE)).isFalse();
    assertThat(SignedFormPdf.hasEveryLetter(copy(SignedFormReaderTest.form("2-parent")), PRACTICE))
        .isTrue();
    var pdf = pdf(copy);
    assertThat(text(pdf))
        .contains(
            BOX_SENTENCE
                + " An empty box stands in the place of each one. The page where this copy was"
                + " downloaded may show them. Otherwise, phone the practice that asks.");
    assertThat(realTexts(pdf)).contains("王小明 Wang");
    assertThat(SignedFormPdf.hasEveryLetter(new FormCopy(List.of(), SIGNED_AT), "王 Clinic"))
        .isFalse();
  }

  @ParameterizedTest
  @CsvSource({"W, 200", "م, 200", "क्ष, 60", "ก, 200", "'Wمक ', 80", "'Anna-Maria ', 30"})
  void nothingLeavesThePage(String sign, int times) throws IOException {
    var name = sign.repeat(times).strip();
    var pdf =
        SignedFormPdf.of(
            new FormCopy(
                List.of(
                    new Heading("The details of " + name),
                    new Detail("Name", name),
                    new Detail("A label that is much too long for its place", name),
                    new Paragraph("The records of " + name + " are sent.")),
                SIGNED_AT),
            REFERENCE,
            name);
    try (var document = Loader.loadPDF(pdf)) {
      var width = document.getPage(0).getMediaBox().getWidth();
      var height = document.getPage(0).getMediaBox().getHeight();
      var count = new int[1];
      new PDFTextStripper() {
        // Every glyph, also one that is no letter by itself.
        @Override
        protected void showGlyph(Matrix place, PDFont font, int code, Vector advance) {
          count[0]++;
          assertThat(place.getTranslateX()).isGreaterThan(MARGIN);
          assertThat(place.getTranslateX() + advance.getX() * place.getScalingFactorX())
              .isLessThan(width - MARGIN);
          assertThat(place.getTranslateY()).isBetween(MARGIN - 10, height - MARGIN);
        }
      }.getText(document);
      assertThat(count[0]).isGreaterThan(4 * times);
    }
  }

  /** Each part of the name is another one, so a part that is lost or twice there would be seen. */
  @ParameterizedTest
  @ValueSource(strings = {"", " "})
  void aVeryLongNameIsCompleteAtEachOfItsPlaces(String between) throws IOException {
    var parts = new ArrayList<String>();
    for (var part = 100; part < 150; part++) {
      parts.add("Ab" + part);
    }
    var name = String.join(between, parts);
    var text =
        text(SignedFormPdf.of(
                new FormCopy(
                    List.of(
                        new Heading("The details of " + name),
                        new Detail("Name", name),
                        new Detail("Date of birth of " + name, "23 April 1961"),
                        new Paragraph("The records of " + name + " are sent.")),
                    SIGNED_AT),
                REFERENCE,
                name))
            .replaceAll(" Page \\d+ ", " ")
            .replace(" ", "");
    var whole = String.join("", parts);
    assertThat(text)
        .startsWith(
            "Copyofthesignedformfor%1$sReference7KQ-4TXThedetailsof%1$sName%1$sDateofbirthof%1$s23April1961Therecordsof%1$saresent."
                .formatted(whole));
  }

  @Test
  void aBlankValueTakesALineToo() throws IOException {
    var heights = heightsOf(pdf(new Detail("First", " "), new Detail("Second", "2")));
    var full = heightsOf(pdf(new Detail("First", "1"), new Detail("Second", "2")));
    assertThat(heights).hasSize(2).isEqualTo(full);
    assertThat(heights.getFirst() - heights.getLast()).isGreaterThan(10);
  }

  /** Where the two labels stand, from the bottom of the page. */
  private static List<Float> heightsOf(byte[] pdf) throws IOException {
    var heights = new ArrayList<Float>();
    try (var document = Loader.loadPDF(pdf)) {
      new PDFTextStripper() {
        @Override
        protected void writeString(String text, List<TextPosition> places) throws IOException {
          super.writeString(text, places);
          if (text.equals("First") || text.equals("Second")) {
            heights.add(places.getFirst().getTextMatrix().getTranslateY());
          }
        }
      }.getText(document);
    }
    return heights;
  }

  @Test
  void aLongFormGoesOnOnTheNextPageAndNothingIsLost() throws IOException {
    var words = "one two three four five six seven eight nine ten ".repeat(200).strip();
    var pdf = pdf(new Paragraph(words), new Heading("The end"));
    try (var document = Loader.loadPDF(pdf)) {
      assertThat(document.getNumberOfPages()).isGreaterThan(2);
    }
    assertThat(text(pdf).replaceAll(" Page \\d+ ", " ")).contains(words + " The end");
  }

  /** Not mirrored, not upside down, and each line in its place in the frame. */
  @Test
  void theSignatureIsDrawnAsItWasOnTheScreen() throws IOException {
    var strokes = List.of(List.of(100, 50, 400, 100, 700, 350), List.of(900, 20));
    var frame = new ArrayList<Float>();
    var drawn = new ArrayList<List<Integer>>();
    try (var document = Loader.loadPDF(pdf(new Drawing(new DrawnSignature(strokes))))) {
      var numbers = new ArrayList<Float>();
      for (var token : new PDFStreamParser(document.getPage(0)).parse()) {
        if (token instanceof COSNumber number) {
          numbers.add(number.floatValue());
        } else if (token instanceof Operator command) {
          switch (command.getName()) {
            case "re" -> frame.addAll(numbers);
            case "m" -> drawn.add(new ArrayList<>(onTheScreen(numbers, frame)));
            case "l" -> drawn.getLast().addAll(onTheScreen(numbers, frame));
            // Nothing else moves, turns or bends what is drawn.
            case "cm", "c", "v", "y", "h" -> throw new AssertionError(command.getName());
            default -> {}
          }
          numbers.clear();
        }
      }
    }
    assertThat(frame.get(2) / frame.get(3)).isCloseTo(2.5f, within(0.01f));
    // A dot is a line to where it is.
    assertThat(drawn).containsExactly(strokes.getFirst(), List.of(900, 20, 900, 20));
  }

  /** In the field of 1000 by 400 that begins at the top left. */
  private static List<Integer> onTheScreen(List<Float> place, List<Float> frame) {
    var scale = 1000 / frame.get(2);
    return List.of(
        Math.round((place.get(0) - frame.get(0)) * scale),
        Math.round((frame.get(1) + frame.get(3) - place.get(1)) * scale));
  }

  @Test
  void aDotInADrawingCanBeSeen() throws IOException {
    var line = List.of(100, 100, 400, 100);
    var without = darkIn(new DrawnSignature(List.of(line)));
    assertThat(darkIn(new DrawnSignature(List.of(line, List.of(800, 300))))).isGreaterThan(without);
  }

  private static int darkIn(DrawnSignature signature) throws IOException {
    BufferedImage picture;
    try (var document = Loader.loadPDF(pdf(new Drawing(signature)))) {
      picture = new PDFRenderer(document).renderImageWithDPI(0, 144);
    }
    var dark = 0;
    for (var x = 0; x < picture.getWidth(); x++) {
      for (var y = 0; y < picture.getHeight(); y++) {
        dark += (picture.getRGB(x, y) & 0xff) < 128 ? 1 : 0;
      }
    }
    return dark;
  }

  /**
   * The fonts are the files that their makers gave out, and their licence came with them. Another
   * version can have other glyphs, so it needs a new look at every alphabet.
   */
  @ParameterizedTest
  @CsvSource({
    "NotoSans, 478c558ea716033cd60c03438f628dfa75694dcf6b5f6d505a2f05fd2b4f3823",
    "NotoSansArabic, bdff3e5659d67e67def05b33f749683b9376ae819d65d3dd62ac4640b3aaef48",
    "NotoSansDevanagari, 4e3c66638958c3e2ab5d37f47a8deb89fffeb7be9985c665a519bbc7ba762313",
    "NotoSansHebrew, cdefaf8efd47045f6820928eba84db5bed7557539328952b5f828315485e02ee",
    "NotoSansThai, 61cf814eec46b294d6ea4401ac295d0cecd5207bd2331dcc5a15e7301d30ee44"
  })
  void theFontsAreTheOnesThatWereChecked(String font, String hash) throws Exception {
    assertThat(
            HexFormat.of()
                .formatHex(
                    MessageDigest.getInstance("SHA-256").digest(resource(font + "-Regular.ttf"))))
        .isEqualTo(hash);
    assertThat(new String(resource("OFL.txt"), StandardCharsets.UTF_8))
        .contains("SIL OPEN FONT LICENSE Version 1.1");
  }

  private static byte[] resource(String name) {
    try (var file = SignedFormPdf.class.getResourceAsStream(name)) {
      return file.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
