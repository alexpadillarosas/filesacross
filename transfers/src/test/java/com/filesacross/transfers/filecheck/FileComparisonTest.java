package com.filesacross.transfers.filecheck;

import static com.filesacross.transfers.files.InventedPatient.OTHER;
import static com.filesacross.transfers.files.InventedPatient.ZEBEDEE;
import static java.nio.charset.StandardCharsets.UTF_16;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.transfers.filecheck.CheckProgram.Question;
import com.filesacross.transfers.files.InventedFiles;
import com.filesacross.transfers.files.InventedPatient;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification;
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationFileAttachment;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What the check says about whole files, compared with the person of the Request (Story 4.4). */
class FileComparisonTest {

  private static final long DOTS = 1_000_000_000L;
  private static final Limits LIMITS =
      new Limits(64L << 20, 100, 3, EnumSet.allOf(Kind.class), DOTS);
  private static final Wanted WANTED = new Wanted(ZEBEDEE.name(), null, ZEBEDEE.birth());
  private static final String DATE = "9 March 1984";

  @TempDir Path folder;

  private final String name = UUID.randomUUID().toString();

  @AfterEach
  void nothingElseIsInTheFolder() throws IOException {
    try (var files = Files.list(folder)) {
      assertThat(files.map(file -> file.getFileName().toString())).isSubsetOf(name);
    }
  }

  private String check(Kind kind, byte[] content) {
    return check(kind, content, 200, 5_000);
  }

  private String check(Kind kind, byte[] content, int pages, int letters) {
    put(content);
    return CheckProgram.answer(
        folder, new Question(name, kind, LIMITS, 60, pages, letters, WANTED));
  }

  private Path put(byte[] content) {
    try {
      return Files.write(folder.resolve(name), content);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private String checkXml(String content) {
    return check(Kind.XML, content.getBytes(UTF_8));
  }

  /** Each text is a page, and each of its lines one there. */
  static byte[] pdf(String... pages) throws IOException {
    try (var document = new PDDocument()) {
      addPages(document, pages);
      return bytes(document);
    }
  }

  private static void addPages(PDDocument document, String... pages) throws IOException {
    for (var text : pages) {
      var page = new PDPage();
      document.addPage(page);
      try (var content = new PDPageContentStream(document, page)) {
        content.beginText();
        content.setFont(new PDType1Font(FontName.HELVETICA), 8);
        content.setLeading(10);
        content.newLineAtOffset(20, 760);
        for (var line : text.split("\n")) {
          content.showText(line);
          content.newLine();
        }
        content.endText();
      }
    }
  }

  private static byte[] bytes(PDDocument document) throws IOException {
    var out = new ByteArrayOutputStream();
    document.save(out);
    return out.toByteArray();
  }

  private static byte[] pdfWith(String text, String inner, byte[] content) throws IOException {
    try (var document = new PDDocument()) {
      addPages(document, text);
      var description = new PDComplexFileSpecification();
      description.setFile(inner);
      var file = new PDEmbeddedFile(document, new ByteArrayInputStream(content));
      description.setEmbeddedFile(file);
      var pin = new PDAnnotationFileAttachment();
      pin.setFile(description);
      document.getPage(0).setAnnotations(List.of(pin));
      return bytes(document);
    }
  }

  private static byte[] zip(Object... namesAndContents) throws IOException {
    Map<String, byte[]> files = new LinkedHashMap<>();
    for (var at = 0; at < namesAndContents.length; at += 2) {
      files.put((String) namesAndContents[at], (byte[]) namesAndContents[at + 1]);
    }
    return InventedFiles.zip(files);
  }

  private static byte[] export(InventedPatient patient) throws IOException {
    return InventedFiles.xmlExport(patient, InventedFiles.textPdf(patient));
  }

  private static String person(String name, String birth) {
    return "<patient><name>%s</name><dateOfBirth>%s</dateOfBirth></patient>".formatted(name, birth);
  }

  private static String form(String content) {
    return "<inventedExport version='1'>" + content + "</inventedExport>";
  }

  // The example files of Story 4.1

  /** Nothing but a certain other person is refused, and nothing but a match passes. */
  @ParameterizedTest
  @CsvSource({
    "letter.pdf, PASSED MATCHED, PASSED NOT_FOUND",
    "scan.pdf, PASSED NOT_READABLE, PASSED NOT_READABLE",
    "protected.pdf, REFUSED PASSWORD, REFUSED PASSWORD",
    "photo.png, PASSED NOT_READABLE, PASSED NOT_READABLE",
    "photo.jpg, PASSED NOT_READABLE, PASSED NOT_READABLE",
    "photo.tiff, PASSED NOT_READABLE, PASSED NOT_READABLE",
    "export.xml, PASSED MATCHED, REFUSED OTHER_PERSON",
    "plain.zip, PASSED NOT_READABLE, REFUSED OTHER_PERSON",
    "nested.zip, PASSED NOT_READABLE, REFUSED OTHER_PERSON",
    "damaged.pdf, REFUSED DAMAGED, REFUSED DAMAGED",
    "damaged.zip, REFUSED DAMAGED, REFUSED DAMAGED",
    "protected.zip, REFUSED PASSWORD, REFUSED PASSWORD",
    "common-password.zip, REFUSED PASSWORD, REFUSED PASSWORD",
    "extreme.zip, REFUSED TOO_MUCH ZXhwb3J0LnhtbA==, REFUSED TOO_MUCH ZXhwb3J0LnhtbA==",
    // The scanner finds these. In this check they are only what isn't accepted.
    "virus-test.zip, REFUSED NOT_ACCEPTED dmlydXMtdGVzdC50eHQ=, REFUSED NOT_ACCEPTED dmlydXMtdGVzdC50eHQ=",
    "virus-test-protected.zip, REFUSED PASSWORD, REFUSED PASSWORD",
  })
  void everyExampleGivesItsResult(String file, String own, String others) throws IOException {
    var kind = Kind.ofName(file).orElseThrow();
    assertThat(check(kind, InventedFiles.KINDS.get(file).file())).isEqualTo(own);
    put(InventedFiles.KINDS.get(file).file());
    // The same file, for a Request about somebody else.
    var other = new Wanted(OTHER.name(), null, OTHER.birth());
    assertThat(CheckProgram.answer(folder, new Question(name, kind, LIMITS, 60, 200, 5_000, other)))
        .isEqualTo(others);
  }

  /** The one that is left, so that none of them is forgotten: it never gets this far. */
  @Test
  void aTextFileIsNoKindToCompare() {
    assertThat(InventedFiles.KINDS).hasSize(17).containsKey("virus-test.txt");
    assertThat(Kind.ofName("virus-test.txt")).isEmpty();
  }

  /** As they come, alone or in others, the same is said. */
  @ParameterizedTest
  @CsvSource({
    "letter.pdf, MATCHED",
    "scan.pdf, NOT_READABLE",
    "photo.png, NOT_READABLE",
    "photo.jpg, NOT_READABLE",
    "photo.tiff, NOT_READABLE",
    "export.xml, MATCHED",
  })
  void whatIsInsideCounts(String file, String result) throws IOException {
    var content = InventedFiles.KINDS.get(file).file();
    assertThat(check(Kind.ZIP, zip("export.xml", export(ZEBEDEE), file, content)))
        .isEqualTo("PASSED " + result);
    assertThat(check(Kind.PDF, pdfWith(ZEBEDEE.name() + " " + DATE, file, content)))
        .isEqualTo("PASSED " + result);
    var text = Base64.getEncoder().encodeToString(content);
    assertThat(
            checkXml(
                form(
                    person(ZEBEDEE.name(), "1984-03-09")
                        + "<file fileName='"
                        + file
                        + "' encoding='base64'>"
                        + text
                        + "</file>")))
        .isEqualTo("PASSED " + result);
  }

  @Test
  void nothingIsComparedWhenNobodyAsks() throws IOException {
    put(export(OTHER));
    assertThat(
            CheckProgram.answer(folder, new Question(name, Kind.XML, LIMITS, 60, 200, 5_000, null)))
        .isEqualTo("PASSED");
  }

  // XML

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          Zebedee Quillfeather | 1984-03-09 | PASSED MATCHED
          QUILLFEATHER, Zébédée | 1984-03-09 | PASSED MATCHED
          <first>Zebedee</first><last>Quillfeather</last> | 1984-03-09 | PASSED MATCHED
          <![CDATA[Zebedee]]> Quill<![CDATA[feather]]> | 1984-03-09 | PASSED MATCHED
          Zebedee Quill<!-- here -->feather | 1984-03-09 | PASSED MATCHED
          &#90;ebedee Quillfeather | 1984-03-09 | PASSED MATCHED
          Zebedee Quillfeather | <![CDATA[1984-03-09]]> | PASSED MATCHED
          Zebedee John Quillfeather | 1984-03-09 | PASSED DIFFERENT
          Zebedee | 1984-03-09 | PASSED DIFFERENT
          Marigold Thistlewood | 1984-03-09 | REFUSED OTHER_PERSON
          Zebedee Quillfeather | 1984-09-03 | REFUSED OTHER_PERSON
          '' | 1984-09-03 | REFUSED OTHER_PERSON
          '' | 1984-03-09 | PASSED NOT_FOUND
          Zebedee Quillfeather | '' | PASSED NOT_FOUND
          Zebedee Quillfeather | 09/03/1984 | PASSED NOT_FOUND
          Zebedee Quillfeather | 1984-02-30 | PASSED NOT_FOUND
          Zebedee Quillfeather | 84-03-09 | PASSED NOT_FOUND
          Marigold Thistlewood | unknown | PASSED NOT_FOUND
          """)
  void aKnownFormSaysWhoItIs(String who, String birth, String expected) {
    assertThat(checkXml(form(person(who, birth)))).isEqualTo(expected);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "<export><patient><name>Marigold</name><dateOfBirth>1951-11-27</dateOfBirth></patient></export>",
        "<inventedExport><patient><name>A B</name><dateOfBirth>1951-11-27</dateOfBirth></patient></inventedExport>",
        "<inventedExport version='2'><patient><dateOfBirth>1951-11-27</dateOfBirth></patient></inventedExport>",
        "<inventedExport xmlns='urn:x' version='1'><patient><dateOfBirth>1951-11-27</dateOfBirth></patient></inventedExport>",
        "<a>Zebedee Quillfeather 9 March 1984</a>",
        "<inventedExport version='1'/>",
        "<inventedExport version='1'><patient/></inventedExport>",
        "<inventedExport version='1'><patient name='Marigold Lee' dateOfBirth='1951-11-27'/></inventedExport>",
        "<inventedExport version='1'><doctor><dateOfBirth>1951-11-27</dateOfBirth></doctor></inventedExport>",
        "<inventedExport version='1'><seen><patient><dateOfBirth>1951-11-27</dateOfBirth></patient></seen></inventedExport>"
      })
  void whatIsNotKnownIsAskedAbout(String content) {
    assertThat(checkXml(content)).isEqualTo("PASSED NOT_FOUND");
  }

  /** The doctor and the mother in a file are not the ones that it is about. */
  @Test
  void onlyThePlaceOfThePersonCounts() {
    assertThat(
            checkXml(
                form(
                    "<doctor><name>Ottoline Example</name><dateOfBirth>1951-11-27</dateOfBirth></doctor>"
                        + "<patient><mother><name>Marigold</name><dateOfBirth>1951-11-27</dateOfBirth>"
                        + "</mother><name>Zebedee Quillfeather</name>"
                        + "<dateOfBirth>1984-03-09</dateOfBirth></patient>")))
        .isEqualTo("PASSED MATCHED");
  }

  @Test
  void severalPeopleAreRefused() throws IOException {
    var own = person("Zebedee Quillfeather", "1984-03-09");
    var other = person("Marigold Thistlewood", "1951-11-27");
    var twin = person("Barnaby Quillfeather", "1984-03-09");
    assertThat(checkXml(form(own + other))).isEqualTo("REFUSED SEVERAL_PEOPLE");
    assertThat(checkXml(form(other + own))).isEqualTo("REFUSED SEVERAL_PEOPLE");
    assertThat(checkXml(form(own + twin))).isEqualTo("REFUSED SEVERAL_PEOPLE");
    assertThat(checkXml(form(own + own))).isEqualTo("PASSED MATCHED");
    assertThat(checkXml(form(own + "<patient/>"))).isEqualTo("PASSED NOT_FOUND");
    // And without the name of the one inside, which can be a name.
    var files = zip("a.xml", export(ZEBEDEE), "Marigold Thistlewood.xml", export(OTHER));
    assertThat(check(Kind.ZIP, files)).isEqualTo("REFUSED SEVERAL_PEOPLE");
    assertThat(check(Kind.ZIP, zip("Marigold Thistlewood.xml", export(OTHER))))
        .isEqualTo("REFUSED OTHER_PERSON");
  }

  /** In both orders, and only when that text is the one of the person. */
  @Test
  void aPdfThatFitsBesideSomebodyElseIsSeveralPeople() throws IOException {
    var own = pdf(ZEBEDEE.name() + " " + DATE);
    var letter = pdf("Dear doctor");
    var other = export(OTHER);
    assertThat(check(Kind.PDF, pdfWith(ZEBEDEE.name() + " " + DATE, "a.xml", other)))
        .isEqualTo("REFUSED SEVERAL_PEOPLE");
    assertThat(check(Kind.ZIP, zip("a.xml", other, "b.pdf", own)))
        .isEqualTo("REFUSED SEVERAL_PEOPLE");
    assertThat(check(Kind.ZIP, zip("b.pdf", own, "a.xml", other)))
        .isEqualTo("REFUSED SEVERAL_PEOPLE");
    assertThat(check(Kind.ZIP, zip("a.xml", other, "b.pdf", letter, "c.pdf", own)))
        .isEqualTo("REFUSED SEVERAL_PEOPLE");
    assertThat(check(Kind.ZIP, zip("a.xml", other, "b.pdf", letter)))
        .isEqualTo("REFUSED OTHER_PERSON");
  }

  /** As in the last try: no PDF is opened for it, and everything else is as before. */
  @Test
  void withoutPagesOnlyKnownFormsAreCompared() throws IOException {
    var own = pdf(ZEBEDEE.name() + " " + DATE);
    assertThat(check(Kind.PDF, own, 0, 5_000)).isEqualTo("PASSED NOT_FOUND");
    assertThat(check(Kind.XML, form(person(ZEBEDEE.name(), "1984-03-09")).getBytes(UTF_8), 0, 9))
        .isEqualTo("PASSED MATCHED");
    assertThat(check(Kind.ZIP, zip("b.pdf", own, "a.xml", export(OTHER)), 0, 5_000))
        .isEqualTo("REFUSED OTHER_PERSON");
  }

  @Test
  void anXmlIsReadInEveryWayOfWritingIt() {
    var text = form(person("Zébédée Quillfeather", "1984-03-09"));
    assertThat(checkXml("\ufeff" + text)).isEqualTo("PASSED MATCHED");
    assertThat(check(Kind.XML, text.getBytes(UTF_16))).isEqualTo("PASSED MATCHED");
    var latin = "<?xml version='1.0' encoding='ISO-8859-1'?>" + text;
    assertThat(check(Kind.XML, latin.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)))
        .isEqualTo("PASSED MATCHED");
  }

  @Test
  void aNameWithoutAnEndNeedsNoMemory() {
    var long1 = "Zebedee Quillfeather " + "x".repeat(3_000_000);
    assertThat(checkXml(form(person(long1, "1984-03-09")))).isEqualTo("PASSED NOT_FOUND");
    assertThat(checkXml(form(person(long1, "1984-03-10")))).isEqualTo("REFUSED OTHER_PERSON");
    assertThat(checkXml(form(person("a", "1984-03-09" + "0".repeat(3_000_000)))))
        .isEqualTo("PASSED NOT_FOUND");
    // What stands behind very many spaces counts, too, and nobody kept it.
    var spaces = " ".repeat(2_000);
    assertThat(
            checkXml(form(person("Zebedee Quillfeather" + spaces + "Marigold Lee", "1984-03-09"))))
        .isEqualTo("PASSED NOT_FOUND");
    assertThat(
            checkXml(form(person("Marigold Lee" + spaces + "Zebedee Quillfeather", "1984-03-09"))))
        .isEqualTo("PASSED NOT_FOUND");
    assertThat(checkXml(form(person("Zebedee Quillfeather", "1984-03-09" + spaces + "1951-11-27"))))
        .isEqualTo("PASSED NOT_FOUND");
    assertThat(checkXml(form(person(" ".repeat(1_900) + "Zebedee Quillfeather", "1984-03-09"))))
        .isEqualTo("PASSED MATCHED");
  }

  /** Nothing is kept of it but how deep it is. */
  @Test
  void theNextPersonStartsAgain() {
    var deep = "<a>".repeat(150) + "Marigold" + "</a>".repeat(150);
    var own = person("Zebedee Quillfeather", "1984-03-09");
    assertThat(checkXml(form(deep + own + deep))).isEqualTo("PASSED MATCHED");
    assertThat(
            checkXml(
                form(
                    "<patient><name>Zebedee <b><c>Quill</c></b></name>"
                        + deep
                        + "<x><name>Marigold</name></x><name>feather</name>"
                        + "<dateOfBirth>1984-03-09</dateOfBirth></patient>")))
        .isEqualTo("PASSED MATCHED");
    assertThat(
            checkXml(form(own + "<patient><dateOfBirth>1984-03-09</dateOfBirth></patient>" + own)))
        .isEqualTo("PASSED NOT_FOUND");
    assertThat(checkXml(form("<patient>" + own + "</patient>"))).isEqualTo("PASSED NOT_FOUND");
  }

  // PDF

  @Test
  void aPdfIsSearchedPageByPage() throws IOException {
    assertThat(check(Kind.PDF, pdf("Dear doctor", "Zebedee Quillfeather\nborn " + DATE)))
        .isEqualTo("PASSED MATCHED");
    assertThat(check(Kind.PDF, pdf("Zebedee Quillfeather", DATE))).isEqualTo("PASSED NOT_FOUND");
    assertThat(check(Kind.PDF, pdf("Zebedee Quillfeather"))).isEqualTo("PASSED NOT_FOUND");
    assertThat(check(Kind.PDF, pdf(DATE))).isEqualTo("PASSED NOT_FOUND");
    assertThat(check(Kind.PDF, pdf("Marigold Thistlewood, 27 November 1951")))
        .isEqualTo("PASSED NOT_FOUND");
    assertThat(check(Kind.PDF, pdf("Dear doctor", ""))).isEqualTo("PASSED NOT_FOUND");
    assertThat(check(Kind.PDF, pdf("12 / 7"))).isEqualTo("PASSED NOT_READABLE");
    assertThat(check(Kind.PDF, pdf(""))).isEqualTo("PASSED NOT_READABLE");
  }

  @Test
  void theDateIsCloseToTheNameInAPdf() throws IOException {
    for (var letters : List.of(300, 301)) {
      // Lines that fit on the page, so that nothing is cut off.
      var between = "\n" + ("x".repeat(60) + "\n").repeat(5) + "x".repeat(letters - 300) + "\n";
      var result = letters == 300 ? "PASSED MATCHED" : "PASSED NOT_FOUND";
      assertThat(check(Kind.PDF, pdf(ZEBEDEE.name() + between + DATE))).isEqualTo(result);
      assertThat(check(Kind.PDF, pdf(DATE + between + ZEBEDEE.name()))).isEqualTo(result);
    }
  }

  /** One that may not be copied from opens without a password, and a person could read it. */
  @Test
  void aPdfThatOnlyForbidsCopyingIsSearched() throws IOException {
    try (var document = new PDDocument()) {
      addPages(document, "Zebedee Quillfeather " + DATE);
      var rights = new AccessPermission();
      rights.setCanExtractContent(false);
      document.protect(new StandardProtectionPolicy("only the owner", "", rights));
      assertThat(check(Kind.PDF, bytes(document))).isEqualTo("PASSED MATCHED");
    }
  }

  @Test
  void whatWasFoundBeforeTheLimitCounts() throws IOException {
    var found = "Zebedee Quillfeather " + DATE;
    var crowded = ("x".repeat(100) + "\n").repeat(60);
    assertThat(check(Kind.PDF, pdf(found, crowded))).isEqualTo("PASSED MATCHED");
    assertThat(check(Kind.PDF, pdf(crowded, found))).isEqualTo("PASSED NOT_FOUND");
    assertThat(check(Kind.PDF, pdf(crowded, found), 200, 6_100)).isEqualTo("PASSED MATCHED");
    // So many letters of one page, and not of all together.
    assertThat(check(Kind.PDF, pdf(crowded, crowded, found), 200, 6_100))
        .isEqualTo("PASSED MATCHED");
    assertThat(check(Kind.PDF, pdf("a", "b", found), 3, 5_000)).isEqualTo("PASSED MATCHED");
    assertThat(check(Kind.PDF, pdf("a", "b", found), 2, 5_000)).isEqualTo("PASSED NOT_FOUND");
  }

  /** The rules of Story 4.3 have the rest of the time. */
  @Test
  void aSearchThatTakesTooLongIsNoRefusal() throws IOException {
    var file = put(pdf("Zebedee Quillfeather " + DATE));
    var none = new PdfSearch.Limits(200, 5_000, Duration.ZERO);
    assertThat(new PdfSearch(WANTED, none, 1 << 20).look(file)).isEqualTo(Compared.NOT_FOUND);
    var examination = new Examination(LIMITS, folder, WANTED, none);
    assertThat(examination.look(file, Kind.PDF)).isEqualTo(Compared.NOT_FOUND);
  }

  @Test
  void theRulesHaveHalfOfTheTime() throws IOException {
    put(new byte[0]);
    var question = new Question(name, Kind.PDF, LIMITS, 60, 200, 5_000, WANTED);
    assertThat(question.searched().time()).isEqualTo(Duration.ofSeconds(30));
  }

  /** The time ends inside a page, too, whether it draws or writes. */
  @ParameterizedTest
  @ValueSource(strings = {"0 0 m\n", "BT (x) Tj ET\n"})
  void onePageWithoutAnEndTakesNoMoreTime(String again) throws IOException {
    try (var document = new PDDocument()) {
      addPages(document, "a");
      var page = document.getPage(0);
      var font = page.getResources().add(new PDType1Font(FontName.HELVETICA)).getName();
      var drawn =
          "BT /%s 8 Tf ET\n".formatted(font)
              + again.repeat(3_000_000)
              + "BT 20 700 Td (Zebedee Quillfeather %s) Tj ET\n".formatted(DATE);
      page.setContents(
          new PDStream(
              document, new ByteArrayInputStream(drawn.getBytes(UTF_8)), COSName.FLATE_DECODE));
      var file = put(bytes(document));
      var time = Duration.ofMillis(200);
      var search = new PdfSearch(WANTED, new PdfSearch.Limits(9, 9_000_000, time), 1 << 30);
      var start = System.nanoTime();
      assertThat(search.look(file)).isEqualTo(Compared.NOT_FOUND);
      assertThat(System.nanoTime() - start).isLessThan(5_000_000_000L);
    }
  }

  @Test
  void theTimeIsForAllPdfsTogether() throws IOException {
    var file = put(pdf(("x".repeat(100) + "\n").repeat(40)));
    var search =
        new PdfSearch(WANTED, new PdfSearch.Limits(200, 50_000, Duration.ofMillis(300)), 1 << 20);
    // A page without the name is no match, and sometime the time is used up, which only the
    // letters can show: then not even they are seen.
    var start = System.nanoTime();
    for (var time = 0; time < 100_000 && System.nanoTime() - start < 20_000_000_000L; time++) {
      search.look(file);
      if (System.nanoTime() - start > 1_000_000_000L) {
        break;
      }
    }
    put(pdf("Zebedee Quillfeather " + DATE));
    assertThat(search.look(file)).isEqualTo(Compared.NOT_FOUND);
  }

  @Test
  void aBrokenFileEndsOnlyTheSearch() throws IOException {
    var file = put(pdf("Zebedee Quillfeather " + DATE));
    // It is no PDF at all for the search, as when its disk is full.
    Files.write(file, new byte[20]);
    assertThat(
            new PdfSearch(WANTED, new PdfSearch.Limits(9, 9_000, Duration.ofSeconds(9)), 1 << 20)
                .look(file))
        .isEqualTo(Compared.NOT_FOUND);
  }

  /** PDFBox itself goes only so deep into what draws itself, and then on with the page. */
  @Test
  void aPageThatDrawsItselfIsSearched() throws IOException {
    try (var document = new PDDocument()) {
      addPages(document, "Zebedee Quillfeather " + DATE);
      var form = new org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject(document);
      form.setBBox(new org.apache.pdfbox.pdmodel.common.PDRectangle(100, 100));
      var resources = new org.apache.pdfbox.pdmodel.PDResources();
      resources.put(COSName.getPDFName("Me"), form);
      form.setResources(resources);
      try (var out = form.getStream().createOutputStream()) {
        out.write("/Me Do".getBytes(UTF_8));
      }
      var page = document.getPage(0);
      page.getResources().put(COSName.getPDFName("Me"), form);
      try (var content =
          new PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND, false)) {
        content.drawForm(form);
      }
      assertThat(check(Kind.PDF, bytes(document))).isEqualTo("PASSED MATCHED");
    }
  }

  // Together

  @Test
  void theWeakestOfAZipCounts() throws IOException {
    var own = export(ZEBEDEE);
    var unknown = "<a/>".getBytes(UTF_8);
    var part = form(person("Zebedee John Quillfeather", "1984-03-09")).getBytes(UTF_8);
    var scan = InventedFiles.scannedPdf(ZEBEDEE);
    assertThat(check(Kind.ZIP, zip("a.xml", own, "b.pdf", InventedFiles.textPdf(ZEBEDEE))))
        .isEqualTo("PASSED MATCHED");
    assertThat(check(Kind.ZIP, zip("a.xml", own, "b.pdf", scan))).isEqualTo("PASSED NOT_READABLE");
    assertThat(check(Kind.ZIP, zip("a.xml", own, "b.pdf", scan, "c.xml", unknown)))
        .isEqualTo("PASSED NOT_FOUND");
    assertThat(check(Kind.ZIP, zip("a.xml", own, "c.xml", unknown, "d.xml", part, "b.pdf", scan)))
        .isEqualTo("PASSED DIFFERENT");
    assertThat(check(Kind.ZIP, zip("a.xml", own, "b.pdf", pdf("Dear doctor"))))
        .isEqualTo("PASSED NOT_FOUND");
  }

  /** Wherever the unsafe one stands, its reason is said, because only then all was looked at. */
  @Test
  void whatIsUnsafeIsRefusedForThat() throws IOException {
    var refused =
        "REFUSED NOT_ACCEPTED " + Base64.getEncoder().encodeToString("setup.exe".getBytes(UTF_8));
    assertThat(check(Kind.ZIP, zip("a.xml", export(OTHER), "setup.exe", new byte[3])))
        .isEqualTo(refused);
    assertThat(check(Kind.ZIP, zip("setup.exe", new byte[3], "a.xml", export(OTHER))))
        .isEqualTo(refused);
  }
}
