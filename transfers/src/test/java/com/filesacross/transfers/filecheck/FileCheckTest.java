package com.filesacross.transfers.filecheck;

import static com.filesacross.transfers.files.InventedPatient.ZEBEDEE;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_16;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.transfers.filecheck.CheckProgram.Question;
import com.filesacross.transfers.files.InventedFiles;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdfwriter.compress.CompressParameters;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentNameDictionary;
import org.apache.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification;
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationFileAttachment;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What the check of a file accepts and refuses (Story 4.3: DISGUISED, TRAPS). */
class FileCheckTest {

  private static final long DOTS = 1_000_000_000L;
  private static final Limits LIMITS =
      new Limits(64L << 20, 100, 3, EnumSet.allOf(Kind.class), DOTS);

  private static final String GOOD = "<export><name>Invented</name></export>";

  @TempDir Path folder;

  private UUID name;

  @BeforeEach
  void aName() {
    name = UUID.randomUUID();
  }

  /** Whatever it says, nothing that came out of the file stays. */
  @AfterEach
  void nothingElseIsInTheFolder() throws IOException {
    try (var files = Files.list(folder)) {
      assertThat(files.map(file -> file.getFileName().toString())).isSubsetOf(name.toString());
    }
  }

  private String check(Kind kind, byte[] content) {
    return check(kind, content, LIMITS);
  }

  private String check(Kind kind, byte[] content, Limits limits) {
    try {
      Files.write(folder.resolve(name.toString()), content);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return CheckProgram.answer(folder, new Question(name.toString(), kind, limits, 60, 1, 1, null));
  }

  private static String refused(Why why) {
    return "REFUSED " + why;
  }

  private static String refused(Why why, String inner) {
    return refused(why) + " " + Base64.getEncoder().encodeToString(inner.getBytes(UTF_8));
  }

  private static byte[] zip(String name, byte[] content) {
    return InventedZip.of(name, content).bytes();
  }

  private static byte[] xml(String content) {
    return content.getBytes(UTF_8);
  }

  /** With one file attached to a page, and named in the list of all of them. */
  private static byte[] pdfWith(String name, byte[] content) throws IOException {
    try (var document = new PDDocument()) {
      var page = new PDPage();
      document.addPage(page);
      var file = new PDEmbeddedFile(document, new ByteArrayInputStream(content));
      file.getCOSObject().removeItem(COSName.TYPE);
      var description = new PDComplexFileSpecification();
      description.setFile(name);
      description.setEmbeddedFile(file);
      var pin = new PDAnnotationFileAttachment();
      pin.setFile(description);
      page.setAnnotations(List.of(pin));
      return bytes(document);
    }
  }

  private static byte[] bytes(PDDocument document) throws IOException {
    var out = new ByteArrayOutputStream();
    document.save(out);
    return out.toByteArray();
  }

  /** Each object as text at its place, and none in a stream with others. */
  private static String text(PDDocument document) throws IOException {
    var out = new ByteArrayOutputStream();
    document.save(out, CompressParameters.NO_COMPRESSION);
    return out.toString(ISO_8859_1);
  }

  static Stream<Arguments> goodFiles() {
    return Stream.of(
            "letter.pdf",
            "scan.pdf",
            "photo.png",
            "photo.jpg",
            "photo.tiff",
            "export.xml",
            "plain.zip",
            "nested.zip")
        .map(name -> Arguments.of(name, Kind.ofName(name).orElseThrow()));
  }

  @ParameterizedTest
  @MethodSource("goodFiles")
  void aGoodFilePasses(String file, Kind kind) {
    assertThat(check(kind, InventedFiles.KINDS.get(file).file())).isEqualTo("PASSED");
  }

  @ParameterizedTest
  @MethodSource("goodFiles")
  void aGoodFilePassesInsideAnotherOne(String file, Kind kind) throws IOException {
    var content = InventedFiles.KINDS.get(file).file();
    var more = new Limits(64L << 20, 100, 4, EnumSet.allOf(Kind.class), DOTS);
    assertThat(check(Kind.ZIP, zip("a/b/" + file, content), more)).isEqualTo("PASSED");
    assertThat(check(Kind.PDF, pdfWith(file, content), more)).isEqualTo("PASSED");
    assertThat(check(Kind.XML, InventedFiles.xmlExport(ZEBEDEE, content), more).split(" ")[0])
        .isEqualTo(kind == Kind.PDF ? "PASSED" : "REFUSED");
  }

  @ParameterizedTest
  @MethodSource("goodFiles")
  void aFileIsWhatItsNameSays(String file, Kind kind) {
    var content = InventedFiles.KINDS.get(file).file();
    for (var other : EnumSet.complementOf(EnumSet.of(kind))) {
      assertThat(check(other, content)).as("%s", other).isEqualTo(refused(Why.WRONG_KIND));
    }
  }

  /** Things that nobody may send, whatever they are called. */
  static Map<String, byte[]> disguised() {
    var all = new LinkedHashMap<String, byte[]>();
    var program = new byte[2048];
    program[0] = 'M';
    program[1] = 'Z';
    program[60] = (byte) 128;
    program[128] = 'P';
    program[129] = 'E';
    all.put("a program for Windows", program);
    all.put("a program for Linux", Arrays.copyOf(new byte[] {0x7f, 'E', 'L', 'F'}, 512));
    all.put("a script", "#!/bin/sh\necho invented\n".getBytes(UTF_8));
    all.put("a batch file", "@echo off\r\necho invented\r\n".getBytes(UTF_8));
    all.put("a page", "<!DOCTYPE html><html><body>Invented</body></html>".getBytes(UTF_8));
    all.put("a page without a type", "\n <HTML><body>Invented</body></HTML>".getBytes(UTF_8));
    all.put("text", "Invented".getBytes(UTF_8));
    all.put("an old Word file", HexBytes.of("d0cf11e0a1b11ae1", 512));
    all.put("RTF", "{\\rtf1 Invented}".getBytes(UTF_8));
    all.put("nothing", new byte[0]);
    all.put("one byte", new byte[] {'%'});
    return all;
  }

  private static final class HexBytes {
    static byte[] of(String start, int length) {
      return Arrays.copyOf(java.util.HexFormat.of().parseHex(start), length);
    }
  }

  static Stream<String> namesOfDisguised() {
    return disguised().keySet().stream();
  }

  /** Alone, in a ZIP, and attached to a PDF and an XML, under each accepted name. */
  @ParameterizedTest
  @MethodSource("namesOfDisguised")
  void aProgramIsRefusedUnderEveryName(String what) throws IOException {
    var content = disguised().get(what);
    for (var kind : Kind.values()) {
      assertThat(check(kind, content)).as("%s", kind).startsWith("REFUSED ");
      var file = "record.exe." + kind.name().toLowerCase(java.util.Locale.ROOT);
      assertThat(check(Kind.ZIP, zip(file, content)))
          .as("%s in a ZIP", kind)
          .startsWith("REFUSED ")
          .endsWith(" " + Base64.getEncoder().encodeToString(file.getBytes(UTF_8)));
      assertThat(check(Kind.PDF, pdfWith(file, content)))
          .as("%s in a PDF", kind)
          .startsWith("REFUSED ");
    }
    if (content.length > 0) {
      assertThat(check(Kind.XML, InventedFiles.xmlExport(ZEBEDEE, content))).startsWith("REFUSED ");
    }
  }

  /** By their names already, so that nothing of them is unpacked. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "setup.exe",
        "letter.pdf.exe",
        "letter.docx",
        "page.html",
        "drawing.svg",
        "book.epub",
        "program.jar",
        "a/b/run.bat",
        "noending",
        ".pdf",
        "folder.pdf/readme",
        "__MACOSX/._letter.pdf/x.DS_Store",
        "letter.pdf ",
        "letter.pdf.",
      })
  void whatIsNotAcceptedIsRefusedInside(String file) throws IOException {
    var pdf = InventedFiles.textPdf(ZEBEDEE);
    assertThat(check(Kind.ZIP, zip(file, pdf))).isEqualTo(refused(Why.NOT_ACCEPTED, file.strip()));
    assertThat(check(Kind.PDF, pdfWith(file, pdf)))
        .isEqualTo(refused(Why.NOT_ACCEPTED, file.strip()));
  }

  /** D-106, open: refused as every other file that isn't expected, and named. */
  @Test
  void theHelperFilesOfAMacAreRefused() throws IOException {
    var pdf = InventedFiles.textPdf(ZEBEDEE);
    assertThat(
            check(
                Kind.ZIP,
                InventedZip.of("letter.pdf", pdf)
                    .and("__MACOSX/._letter.pdf", new byte[9])
                    .bytes()))
        .isEqualTo(refused(Why.WRONG_KIND, "__MACOSX/._letter.pdf"));
    assertThat(
            check(
                Kind.ZIP, InventedZip.of("letter.pdf", pdf).and(".DS_Store", new byte[9]).bytes()))
        .isEqualTo(refused(Why.NOT_ACCEPTED, ".DS_Store"));
  }

  @Test
  void aKindThatIsSwitchedOffIsRefusedInside() throws IOException {
    var limits = new Limits(64L << 20, 100, 3, EnumSet.complementOf(EnumSet.of(Kind.PNG)), DOTS);
    var png = InventedFiles.image(ZEBEDEE, "png");
    assertThat(check(Kind.ZIP, zip("photo.png", png), limits))
        .isEqualTo(refused(Why.NOT_ACCEPTED, "photo.png"));
    // It was accepted when it was added.
    assertThat(check(Kind.PNG, png, limits)).isEqualTo("PASSED");
  }

  @ParameterizedTest
  @ValueSource(strings = {"[Content_Types].xml", "mimetype", "META-INF/MANIFEST.MF"})
  void aWordFileOrABookIsNoZipOfRecords(String part) {
    var office = InventedZip.of(part, xml(GOOD)).and("word/document.xml", xml(GOOD)).bytes();
    assertThat(check(Kind.ZIP, office)).isEqualTo(refused(Why.WRONG_KIND));
    assertThat(check(Kind.ZIP, zip("export.zip", office)))
        .isEqualTo(refused(Why.WRONG_KIND, "export.zip"));
  }

  @ParameterizedTest
  @EnumSource(
      value = Kind.class,
      names = {"ZIP"},
      mode = EnumSource.Mode.EXCLUDE)
  void nothingIsAZipAtTheSameTime(Kind kind) throws IOException {
    var good =
        InventedFiles.KINDS.entrySet().stream()
            .filter(one -> goodFiles().anyMatch(all -> all.get()[0].equals(one.getKey())))
            .filter(one -> Kind.ofName(one.getKey()).orElseThrow() == kind)
            .findFirst()
            .orElseThrow()
            .getValue()
            .make();
    var both = new ByteArrayOutputStream();
    both.writeBytes(good);
    both.writeBytes(zip("setup.exe", new byte[9]));
    assertThat(check(kind, both.toByteArray())).isEqualTo(refused(Why.WRONG_KIND));
  }

  /** A ZIP whose index names a program. Its own comment says that it is longer or shorter. */
  private static byte[] hidden(Integer commentLength, int behind) {
    var zip = InventedZip.of("other.exe", xml(GOOD));
    zip.commentLength = commentLength;
    zip.behind = new byte[behind];
    return zip.bytes();
  }

  /**
   * An attached ZIP near the end is looked into. That excuses no other one, and not a part of it.
   */
  @Test
  void anAttachedZipExcusesNoOther() throws IOException {
    var attached = zip("letter.pdf", InventedFiles.textPdf(ZEBEDEE));
    var more = new Limits(64L << 20, 100, 4, EnumSet.allOf(Kind.class), DOTS);
    var pdf = pdfWith("letters.zip", attached);
    assertThat(new String(pdf, ISO_8859_1)).contains(new String(attached, ISO_8859_1));
    assertThat(check(Kind.PDF, pdf, more)).isEqualTo("PASSED");
    for (var other : List.of(hidden(5, 0), hidden(0, 3))) {
      var both = new ByteArrayOutputStream();
      both.writeBytes(pdf);
      both.writeBytes(other);
      both.writeBytes("\n%%EOF".getBytes(UTF_8));
      assertThat(check(Kind.PDF, both.toByteArray(), more)).isEqualTo(refused(Why.WRONG_KIND));
    }
  }

  /** Most programs take the last mark for an end that has an index, whatever else it says. */
  @ParameterizedTest
  @EnumSource(
      value = Kind.class,
      names = {"ZIP"},
      mode = EnumSource.Mode.EXCLUDE)
  void nothingIsAlsoAZipWhoseEndIsWrong(Kind kind) throws IOException {
    var file =
        switch (kind) {
          case PDF -> InventedFiles.textPdf(ZEBEDEE);
          case XML -> xml(GOOD);
          default -> InventedFiles.image(ZEBEDEE, kind.name().toLowerCase(java.util.Locale.ROOT));
        };
    for (var zip : List.of(hidden(5, 0), hidden(0, 3), hidden(9, 3), longZip())) {
      var both = new ByteArrayOutputStream();
      both.writeBytes(file);
      both.writeBytes(zip);
      if (kind == Kind.PDF) {
        both.writeBytes("\n%%EOF".getBytes(UTF_8));
      }
      assertThat(check(kind, both.toByteArray())).isEqualTo(refused(Why.WRONG_KIND));
      var name = "a." + kind.name().toLowerCase(java.util.Locale.ROOT);
      assertThat(check(Kind.ZIP, zip(name, both.toByteArray())))
          .isEqualTo(refused(Why.WRONG_KIND, name));
    }
  }

  private static byte[] longZip() {
    var zip = InventedZip.of("other.exe", xml(GOOD));
    zip.isLong = true;
    zip.commentLength = 7;
    return zip.bytes();
  }

  /** The four bytes of the mark come by chance, and then what follows them leads nowhere. */
  @Test
  void theMarkOfAZipAloneIsNoZip() throws IOException {
    var chance = new java.util.Random(44);
    var png = InventedFiles.image(ZEBEDEE, "png");
    for (var time = 0; time < 200; time++) {
      var data = new byte[60_000];
      chance.nextBytes(data);
      for (var mark = 0; mark < 50; mark++) {
        ByteBuffer.wrap(data).putInt(chance.nextInt(data.length - 4), 0x504b0506);
      }
      assertThat(check(Kind.PNG, withChunk(png, data))).isEqualTo("PASSED");
    }
  }

  /** Before the last chunk, where a program may keep what it likes. */
  private static byte[] withChunk(byte[] png, byte[] data) {
    var all = ByteBuffer.allocate(png.length + data.length + 12);
    all.put(png, 0, png.length - 12).putInt(data.length).put("inVt".getBytes(UTF_8)).put(data);
    return all.putInt(0).put(png, png.length - 12, 12).array();
  }

  @Test
  void aPasswordIsNeverTried() throws IOException {
    for (var file : List.of("protected.zip", "common-password.zip", "virus-test-protected.zip")) {
      var content = InventedFiles.KINDS.get(file).file();
      assertThat(check(Kind.ZIP, content)).as(file).isEqualTo(refused(Why.PASSWORD));
      assertThat(check(Kind.ZIP, zip("in.zip", content)))
          .isEqualTo(refused(Why.PASSWORD, "in.zip"));
    }
    var pdf = InventedFiles.protectedPdf(ZEBEDEE);
    assertThat(check(Kind.PDF, pdf)).isEqualTo(refused(Why.PASSWORD));
    assertThat(check(Kind.ZIP, zip("a/in.pdf", pdf))).isEqualTo(refused(Why.PASSWORD, "a/in.pdf"));
    assertThat(check(Kind.PDF, pdfWith("in.pdf", pdf))).isEqualTo(refused(Why.PASSWORD, "in.pdf"));
    assertThat(check(Kind.XML, InventedFiles.xmlExport(ZEBEDEE, pdf)))
        .isEqualTo(refused(Why.PASSWORD, "letter.pdf"));
  }

  /** It opens for everybody, and only says who may print it. */
  @Test
  void aPdfThatOnlyLimitsPrintingPasses() throws IOException {
    try (var document = new PDDocument()) {
      document.addPage(new PDPage());
      var policy = new StandardProtectionPolicy("invented", "", new AccessPermission());
      policy.setEncryptionKeyLength(256);
      document.protect(policy);
      assertThat(check(Kind.PDF, bytes(document))).isEqualTo("PASSED");
    }
  }

  @Test
  void whatWasCutOffIsDamaged() throws IOException {
    for (var file : goodFiles().map(all -> (String) all.get()[0]).toList()) {
      var kind = Kind.ofName(file).orElseThrow();
      var cut = InventedFiles.cutOff(InventedFiles.KINDS.get(file).file());
      assertThat(check(kind, cut)).as(file).isEqualTo(refused(Why.DAMAGED));
      assertThat(check(Kind.ZIP, zip(file, cut))).isEqualTo(refused(Why.DAMAGED, file));
    }
  }

  /** With its list at the beginning, so that a cut takes only the picture. */
  private static byte[] tiff(ByteOrder order, int places, int lengths, int type, int pieces) {
    var size = type == 3 ? 2 : 4;
    var file = ByteBuffer.allocate(64 + 2 * size * pieces + 10 * pieces).order(order);
    file.put(order == ByteOrder.BIG_ENDIAN ? new byte[] {'M', 'M'} : new byte[] {'I', 'I'});
    file.putShort((short) 42).putInt(8).putShort((short) 4);
    file.putShort((short) 256).putShort((short) 4).putInt(1).putInt(5);
    file.putShort((short) 257).putShort((short) 4).putInt(1).putInt(5);
    var isHere = size * pieces <= 4;
    var values = List.of(places, lengths);
    for (var list = 0; list < 2; list++) {
      file.putShort((short) (int) values.get(list)).putShort((short) type).putInt(pieces);
      var from = isHere ? file.position() : 64 + list * size * pieces;
      if (!isHere) {
        file.putInt(from);
      }
      for (var piece = 0; piece < pieces; piece++) {
        var value = list == 1 ? 10 : 64 + 2 * size * pieces + 10 * piece;
        if (type == 3) {
          file.putShort(from + 2 * piece, (short) value);
        } else {
          file.putInt(from + 4 * piece, value);
        }
      }
      file.position(22 + 12 * (list + 1) + 12);
    }
    return file.array();
  }

  static Stream<Arguments> tiffs() {
    return Stream.of(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)
        .flatMap(order ->
            Stream.of(3, 4)
                .flatMap(type ->
                    Stream.of(1, 2, 3, 2000)
                        .flatMap(pieces ->
                            Stream.of(
                                Arguments.of(order, 273, 279, type, pieces),
                                Arguments.of(order, 324, 325, type, pieces)))));
  }

  /** In strips and in tiles. */
  @ParameterizedTest
  @MethodSource("tiffs")
  void aTiffHasAllOfItsPieces(ByteOrder order, int places, int lengths, int type, int pieces) {
    var whole = tiff(order, places, lengths, type, pieces);
    assertThat(check(Kind.TIFF, whole)).isEqualTo("PASSED");
    assertThat(check(Kind.TIFF, Arrays.copyOf(whole, whole.length - 1)))
        .isEqualTo(refused(Why.DAMAGED));
    assertThat(check(Kind.TIFF, tiff(order, places, 999, type, pieces)))
        .isEqualTo(refused(Why.DAMAGED));
  }

  // Attached files

  /** Each way to name one that a program follows. */
  @Test
  void everyAttachedFileIsFound() throws IOException {
    var program = disguised().get("a program for Windows");
    // In the list of the document, with the mark of its kind.
    try (var document = new PDDocument()) {
      document.addPage(new PDPage());
      var description = new PDComplexFileSpecification();
      description.setFile("letter.pdf");
      description.setFileUnicode("letter.pdf");
      description.setEmbeddedFile(new PDEmbeddedFile(document, new ByteArrayInputStream(program)));
      var tree = new PDEmbeddedFilesNameTreeNode();
      tree.setNames(Map.of("one", description));
      var names = new PDDocumentNameDictionary(document.getDocumentCatalog());
      names.setEmbeddedFiles(tree);
      document.getDocumentCatalog().setNames(names);
      assertThat(check(Kind.PDF, bytes(document))).isEqualTo(refused(Why.WRONG_KIND, "letter.pdf"));
    }
    // Named by nothing, but still marked as one.
    try (var document = new PDDocument()) {
      document.addPage(new PDPage());
      document
          .getDocumentCatalog()
          .getCOSObject()
          .setItem(
              COSName.getPDFName("Invented"),
              new PDEmbeddedFile(document, new ByteArrayInputStream(program)));
      assertThat(check(Kind.PDF, bytes(document))).isEqualTo(refused(Why.NOT_ACCEPTED));
    }
    // The list of its contents is an object of its own.
    try (var document = new PDDocument()) {
      document.addPage(new PDPage());
      var description = new PDComplexFileSpecification();
      description.setFile("letter.pdf");
      var file = new PDEmbeddedFile(document, new ByteArrayInputStream(program));
      file.getCOSObject().removeItem(COSName.TYPE);
      description.setEmbeddedFile(file);
      var files = (COSDictionary) description.getCOSObject().getDictionaryObject(COSName.EF);
      files.setDirect(false);
      description.getCOSObject().setNeedToBeUpdated(true);
      document.getDocumentCatalog().getCOSObject().setItem(COSName.getPDFName("AF"), description);
      var written = bytes(document);
      assertThat(check(Kind.PDF, written)).isEqualTo(refused(Why.WRONG_KIND, "letter.pdf"));
    }
  }

  @Test
  void twoNamesOfOneAttachedFileSayTheSame() throws IOException {
    try (var document = new PDDocument()) {
      document.addPage(new PDPage());
      var description = new PDComplexFileSpecification();
      description.setFile("export.xml");
      description.setFileUnicode("export.pdf");
      description.setEmbeddedFile(
          new PDEmbeddedFile(document, new ByteArrayInputStream(xml(GOOD))));
      document.getDocumentCatalog().getCOSObject().setItem(COSName.getPDFName("AF"), description);
      assertThat(check(Kind.PDF, bytes(document))).isEqualTo(refused(Why.WRONG_KIND, "export.pdf"));
    }
  }

  // A PDF that starts a program (G-11)

  private static COSDictionary launch() {
    var action = new COSDictionary();
    action.setItem(COSName.S, COSName.getPDFName("Launch"));
    action.setString(COSName.F, "invented.exe");
    return action;
  }

  private static COSDictionary withNext(COSBase next) {
    var action = new COSDictionary();
    action.setItem(COSName.S, COSName.getPDFName("GoTo"));
    action.setItem(COSName.getPDFName("Next"), next);
    return action;
  }

  @ParameterizedTest
  @ValueSource(strings = {"open", "own object", "next", "list of next", "annotation", "word"})
  void aPdfStartsNoProgram(String where) throws IOException {
    try (var document = new PDDocument()) {
      var page = new PDPage();
      document.addPage(page);
      var catalog = document.getDocumentCatalog().getCOSObject();
      var open = COSName.getPDFName("OpenAction");
      var action = launch();
      switch (where) {
        case "open" -> {
          action.setDirect(true);
          catalog.setItem(open, action);
        }
        case "own object" -> {
          action.setDirect(false);
          catalog.setItem(open, action);
        }
        case "next" -> catalog.setItem(open, withNext(action));
        case "list of next" -> {
          var list = new COSArray();
          list.add(withNext(new COSArray()));
          list.add(action);
          catalog.setItem(open, withNext(list));
        }
        case "annotation" -> {
          var link = new COSDictionary();
          link.setItem(COSName.SUBTYPE, COSName.getPDFName("Link"));
          link.setItem(COSName.A, action);
          var all = new COSArray();
          all.add(link);
          page.getCOSObject().setItem(COSName.ANNOTS, all);
        }
        default -> {
          // The word itself is an object, so nothing of it stands in the action.
          var bytes =
              text(document)
                  .replace("/Type /Catalog", "/OpenAction << /S 99 0 R >> /Type /Catalog");
          var pdf = "99 0 obj\n/L#61unch\nendobj\n";
          assertThat(check(Kind.PDF, withObject(bytes, pdf))).isEqualTo(refused(Why.NOT_ACCEPTED));
          return;
        }
      }
      var pdf = bytes(document);
      assertThat(check(Kind.PDF, pdf)).isEqualTo(refused(Why.NOT_ACCEPTED));
      assertThat(check(Kind.ZIP, zip("a.pdf", pdf))).isEqualTo(refused(Why.NOT_ACCEPTED, "a.pdf"));
    }
  }

  /** Written anew without its index, so that PDFBox looks for each object itself. */
  private static byte[] withObject(String pdf, String object) {
    var end = pdf.lastIndexOf("xref", pdf.lastIndexOf("startxref") - 1);
    var trailer = pdf.indexOf("trailer", end);
    return (pdf.substring(0, end) + object + pdf.substring(trailer)).getBytes(ISO_8859_1);
  }

  @Test
  void anotherActionIsNoProgram() throws IOException {
    try (var document = new PDDocument()) {
      document.addPage(new PDPage());
      document
          .getDocumentCatalog()
          .getCOSObject()
          .setItem(COSName.getPDFName("OpenAction"), withNext(withNext(new COSArray())));
      assertThat(check(Kind.PDF, bytes(document))).isEqualTo("PASSED");
    }
  }

  static Stream<Arguments> textsInXml() {
    var program = Base64.getEncoder().encodeToString(disguised().get("a program for Windows"));
    var pdf = Base64.getMimeEncoder().encodeToString(InventedFiles.KINDS.get("letter.pdf").file());
    var sum = Base64.getEncoder().encodeToString(TestSums.of("invented"));
    return Stream.of(
        Arguments.of(
            "<a representation='B64'>%s</a>".formatted(program), refused(Why.NOT_ACCEPTED)),
        Arguments.of("<a>%s</a>".formatted(program), refused(Why.NOT_ACCEPTED)),
        Arguments.of("<a><![CDATA[%s]]></a>".formatted(program), refused(Why.NOT_ACCEPTED)),
        Arguments.of("<a b='%s'/>".formatted(program), refused(Why.NOT_ACCEPTED)),
        Arguments.of(
            "<a b='data:application/x;base64,%s'/>".formatted(program), refused(Why.NOT_ACCEPTED)),
        Arguments.of("<a encoding='base64'>%s</a>".formatted(sum), refused(Why.NOT_ACCEPTED)),
        Arguments.of("<a encoding='base64'>not at all!</a>", refused(Why.DAMAGED)),
        Arguments.of("<a>%s!</a>".formatted(program), refused(Why.DAMAGED)),
        Arguments.of(
            "<a encoding='base64' fileName='setup.exe'>%s</a>".formatted(pdf),
            refused(Why.NOT_ACCEPTED, "setup.exe")),
        // A name makes it a file, whatever its content is.
        Arguments.of(
            "<a fileName='run.bat'>%s</a>".formatted(sum), refused(Why.NOT_ACCEPTED, "run.bat")),
        Arguments.of(
            "<a fileName='run.bat'>echo invented</a>", refused(Why.NOT_ACCEPTED, "run.bat")),
        Arguments.of(
            "<a fileName='run.bat'> <b/> %s</a>".formatted(sum),
            refused(Why.NOT_ACCEPTED, "run.bat")),
        Arguments.of("<a FILENAME='a.pdf'>not at all!</a>", refused(Why.DAMAGED, "a.pdf")),
        Arguments.of("<a fileName='a.pdf'>=</a>", refused(Why.DAMAGED, "a.pdf")),
        Arguments.of("<a fileName='a.pdf'>%s</a>".formatted(sum), refused(Why.WRONG_KIND, "a.pdf")),
        // And those that are right.
        Arguments.of("<a fileName='a.pdf'>%s</a>".formatted(pdf), "PASSED"),
        Arguments.of("<a fileName='run.bat'>\n <b>Invented</b>\n</a>", "PASSED"),
        Arguments.of("<a representation='B64'>%s</a>".formatted(pdf), "PASSED"),
        Arguments.of("<a>%s</a>".formatted(pdf), "PASSED"),
        Arguments.of("<a encoding='base64'></a>", "PASSED"),
        Arguments.of("<signature><digest>%s</digest></signature>".formatted(sum), "PASSED"),
        Arguments.of("<a>Seen on 14/08/2025. A sore left elbow</a>", "PASSED"),
        Arguments.of("<a>data: none</a>", "PASSED"),
        Arguments.of("<a>d</a>", "PASSED"));
  }

  private static final class TestSums {
    static byte[] of(String text) {
      try {
        return java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8));
      } catch (java.security.NoSuchAlgorithmException e) {
        throw new IllegalStateException(e);
      }
    }
  }

  @ParameterizedTest
  @MethodSource("textsInXml")
  void aFileInAnXmlIsLookedAt(String content, String expected) {
    assertThat(check(Kind.XML, xml(content))).isEqualTo(expected);
    if (expected.startsWith("REFUSED")) {
      assertThat(check(Kind.ZIP, zip("export.xml", xml(content))))
          .isEqualTo(refused(Why.valueOf(expected.split(" ")[1]), "export.xml"));
    }
  }

  // XML

  static Stream<Arguments> xmls() {
    return Stream.of(
        Arguments.of(GOOD, "PASSED"),
        Arguments.of("<?xml version='1.0'?><?xml-stylesheet href='a.xsl'?><a/>", "PASSED"),
        Arguments.of("<a><b></a>", refused(Why.DAMAGED)),
        Arguments.of("<a/><b/>", refused(Why.DAMAGED)),
        Arguments.of("<a/>MZ", refused(Why.DAMAGED)),
        Arguments.of("<!DOCTYPE a><a/>", refused(Why.NOT_SCANNABLE)),
        Arguments.of("<!DOCTYPE a [<!ENTITY b 'c'>]><a>&b;</a>", refused(Why.NOT_SCANNABLE)),
        Arguments.of("<a>&b;</a>", refused(Why.DAMAGED)),
        Arguments.of("<svg xmlns='http://www.w3.org/2000/svg'/>", refused(Why.WRONG_KIND)),
        Arguments.of("<x:svg xmlns:x='http://www.w3.org/2000/svg'/>", refused(Why.WRONG_KIND)),
        Arguments.of(
            "<x:stylesheet xmlns:x='http://www.w3.org/1999/XSL/Transform' version='1.0'/>",
            refused(Why.WRONG_KIND)),
        Arguments.of("<?mso-application progid='Word.Document'?><a/>", refused(Why.WRONG_KIND)),
        Arguments.of(
            "<a><s:script xmlns:s='http://www.w3.org/1999/xhtml'>b</s:script></a>",
            refused(Why.WRONG_KIND)),
        Arguments.of("<a>".repeat(200) + "</a>".repeat(200), "PASSED"),
        Arguments.of("<a>".repeat(201) + "</a>".repeat(201), refused(Why.TOO_MUCH)));
  }

  @ParameterizedTest
  @MethodSource("xmls")
  void anXmlIsReadToItsEnd(String content, String expected) {
    assertThat(check(Kind.XML, xml(content))).isEqualTo(expected);
    if (!content.contains("<?xml ")) {
      assertThat(check(Kind.XML, content.getBytes(UTF_16))).as("UTF-16").isEqualTo(expected);
    }
  }

  static Stream<Arguments> pagesInXml() {
    var page = "<a xmlns:h='http://www.w3.org/1999/xhtml'>%s</a>";
    return Stream.of(
            "<h:img src='x' onerror='x()'/>",
            "<h:p ONCLICK='x()'>x</h:p>",
            "<h:a href='javascript:x()'>x</h:a>",
            "<h:a href=' java&#10;script&#9;:x()'>x</h:a>",
            "<h:a href='JavaScript:x()'>x</h:a>",
            "<h:img src='data:image/png,x'/>",
            "<h:a xmlns:l='http://www.w3.org/1999/xlink' l:href='vbscript:x'>x</h:a>",
            "<h:iframe src='https://filesacross.com'/>",
            "<h:form/>",
            "<h:object/>",
            "<h:style>x</h:style>",
            "<h:link href='a.css'/>",
            "<h:base href='https://filesacross.com'/>",
            "<h:body/>",
            "<b><c><svg xmlns='http://www.w3.org/2000/svg'/></c></b>",
            "<x:template xmlns:x='http://www.w3.org/1999/XSL/Transform' match='a'/>")
        .map(inner -> Arguments.of(page.formatted(inner)));
  }

  /** A browser shows and runs these, wherever they stand. */
  @ParameterizedTest
  @MethodSource("pagesInXml")
  void anXmlIsNoPageInside(String content) {
    assertThat(check(Kind.XML, xml(content))).isEqualTo(refused(Why.WRONG_KIND));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "href='#s'",
        "href='data:text/xsl,x'",
        "href='https://filesacross.com/a.xsl'",
        "href='//filesacross.com/a.xsl'",
        "href='../a.xsl'",
        "href='&#35;s'",
        "href=''",
        "type='text/xsl'",
        "href='a.xsl' href='#s'"
      })
  void aStyleIsOnlyAFileBesideIt(String said) {
    assertThat(check(Kind.XML, xml("<?xml-stylesheet type='text/xsl' " + said + "?><a/>")))
        .isEqualTo(refused(Why.WRONG_KIND));
  }

  /** Both forms are invented, after the public standards. */
  @Test
  void theTextOfAHealthRecordPasses() {
    assertThat(
            check(
                Kind.XML,
                xml(
                    """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Patient xmlns="http://hl7.org/fhir">
                      <id value="invented"/>
                      <text>
                        <status value="generated"/>
                        <div xmlns="http://www.w3.org/1999/xhtml">
                          <h2>Zebedee Quillfeather</h2>
                          <p style="color: black" class="on">Seen <b>once</b>.<br/>
                            <a href="#more">More</a>, <a name="more">or</a>
                            <a href="Practitioner/1?at=10:30">Dr Example</a>,
                            <a href="mailto:nobody@example.com">email</a>,
                            <a href="https://example.com/a">page</a> <img src="#photo" alt="Photo"/>
                          </p>
                          <table><thead><tr><th>Date</th></tr></thead>
                            <tbody><tr><td colspan="2">14/08/2025</td></tr></tbody></table>
                        </div>
                      </text>
                      <name><family value="Quillfeather"/></name>
                    </Patient>
                    """)))
        .isEqualTo("PASSED");
    assertThat(
            check(
                Kind.XML,
                xml(
                    """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <?xml-stylesheet type="text/xsl" href="CDA.xsl"?>
                    <ClinicalDocument xmlns="urn:hl7-org:v3">
                      <title>Invented letter</title>
                      <component><section><text><paragraph>A sore left elbow</paragraph></text>
                      </section></component>
                    </ClinicalDocument>
                    """)))
        .isEqualTo("PASSED");
  }

  /** As health records may have it. Whatever says that it is a picture is looked into. */
  @Test
  void aPictureCanStandInTheText() throws IOException {
    var png = Base64.getEncoder().encodeToString(InventedFiles.image(ZEBEDEE, "png"));
    assertThat(check(Kind.XML, picture("img src='data:image/png;base64," + png + "'")))
        .isEqualTo("PASSED");
    var program = Base64.getEncoder().encodeToString("MZ and more of a program".getBytes(UTF_8));
    assertThat(check(Kind.XML, picture("img src='data:image/png;base64," + program + "'")))
        .isEqualTo(refused(Why.NOT_ACCEPTED));
    for (var other :
        List.of(
            "a href='data:image/png;base64," + png + "'",
            "img src='data:image/svg+xml;base64," + png + "'",
            "img src='data:text/html;base64," + png + "'",
            "img src='data:image/png,script'")) {
      assertThat(check(Kind.XML, picture(other))).as(other).isEqualTo(refused(Why.WRONG_KIND));
    }
  }

  private static byte[] picture(String element) {
    return xml("<a><div xmlns='http://www.w3.org/1999/xhtml'><" + element + "/></div></a>");
  }

  /** Somebody listens there, and nobody comes. */
  @Test
  void anXmlAsksNobody() throws IOException {
    try (var listener = new ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())) {
      var address = "http://127.0.0.1:" + listener.getLocalPort() + "/";
      for (var content :
          List.of(
              "<!DOCTYPE a SYSTEM '%s'><a/>",
              "<!DOCTYPE a [<!ENTITY b SYSTEM '%s'>]><a>&b;</a>",
              "<!DOCTYPE a [<!ENTITY %% b SYSTEM '%s'> %%b;]><a/>")) {
        assertThat(check(Kind.XML, xml(content.formatted(address))))
            .isEqualTo(refused(Why.NOT_SCANNABLE));
      }
      listener.setSoTimeout(300);
      assertThatThrownBy(listener::accept).isInstanceOf(java.net.SocketTimeoutException.class);
    }
  }

  /** What Java can't read is no damage of the file, and its reader for XML would say so. */
  @Test
  void aDiskThatFailsIsNoDamage() {
    var look = new XmlLook(null, null, null);
    assertThatThrownBy(() -> look.look(folder, Examination.Depth.OUTSIDE))
        .isInstanceOf(DiskException.class);
  }

  @Test
  void anXmlOpensNothingOutside() throws IOException {
    var secret = Files.writeString(folder.resolve("secret"), "invented secret");
    for (var address : List.of(secret.toUri().toString(), "http://127.0.0.1:1/")) {
      assertThat(check(Kind.XML, InventedFiles.xmlWithOutsideReference(address)))
          .isEqualTo(refused(Why.NOT_SCANNABLE));
    }
    Files.delete(secret);
  }

  /** The billion laughs. */
  @Test
  void wordsThatGrowAreRefused() {
    var words = new StringBuilder("<!DOCTYPE a [<!ENTITY w0 'ha'>");
    for (var word = 1; word < 40; word++) {
      words.append("<!ENTITY w%d '%s'>".formatted(word, "&w%d;".formatted(word - 1).repeat(10)));
    }
    assertThat(check(Kind.XML, xml(words + "]><a>&w39;</a>")))
        .isEqualTo(refused(Why.NOT_SCANNABLE));
  }

  // ZIP

  static Stream<Arguments> brokenZips() {
    var links = 0xa000L << 16;
    return Stream.of(
        Arguments.of(
            "a program before it",
            changed(zip -> zip.before = new byte[] {'M', 'Z'}),
            refused(Why.WRONG_KIND)),
        broken("something before it", zip -> zip.before = new byte[] {'P', 'K', 3, 4}, null),
        broken("something between", zip -> zip.between = new byte[3], "a.xml"),
        broken("something behind it", zip -> zip.behind = new byte[3], null),
        broken("one file more in its number", zip -> zip.count = 2, null),
        broken("no file in its number", zip -> zip.count = 0, null),
        broken("a smaller size in the index", zip -> zip.first().sizeInIndex = 3L, "a.xml"),
        broken("a smaller size inside", zip -> zip.first().sizeInside = 3L, "a.xml"),
        broken("a wrong sum", zip -> zip.first().sumInIndex = 3L, "a.xml"),
        broken("a wrong packed size", zip -> zip.first().packedInIndex = 3L, "a.xml"),
        broken(
            "another name inside",
            zip -> zip.first().nameInside = "a.exe".getBytes(UTF_8),
            "a.xml"),
        broken(
            "the same place twice",
            zip -> zip.and("b.xml", xml(GOOD)).entries.get(1).place = 0,
            "a.xml"),
        broken("a second index in the comment", zip -> zip.comment = hidden(null, 0), null),
        broken("one that says too little", zip -> zip.comment = hidden(0, 3), null),
        broken("one that says too much", zip -> zip.comment = hidden(9, 0), null),
        broken("a long index in the comment", zip -> zip.comment = longZip(), null),
        broken("a file in the comment", zip -> zip.comment = new byte[] {'P', 'K', 3, 4}, null),
        broken("an entry in the comment", zip -> zip.comment = new byte[] {'P', 'K', 1, 2}, null),
        broken(
            "a comment that says too much",
            zip -> {
              zip.comment = new byte[3];
              zip.commentLength = 4;
            },
            null),
        broken(
            "a comment that says too little",
            zip -> {
              zip.comment = new byte[3];
              zip.commentLength = 2;
            },
            null),
        broken(
            "a content whose end nobody knows",
            zip -> {
              zip.first().way = 0;
              zip.first().isSizeAfter = true;
            },
            null),
        broken(
            "something behind the packed content",
            zip -> zip.first().behindPacked = new byte[3],
            "a.xml"),
        broken(
            "a short number of files beside the long one",
            zip -> {
              zip.isLong = true;
              zip.shortCount = 2;
            },
            null),
        broken(
            "a short place beside the long one",
            zip -> {
              zip.isLong = true;
              zip.shortStart = 3;
            },
            null),
        broken("a second disk", zip -> zip.disk = 1, null),
        broken("a file on a second disk", zip -> zip.first().disk = 1, null),
        broken(
            "a second name inside", zip -> zip.first().moreInside = secondName("a.exe"), "a.xml"),
        broken(
            "a folder with packed content",
            zip -> {
              rename(zip, "a/");
              zip.first().content = new byte[0];
              zip.first().packed = new byte[3];
              zip.and("b.xml", xml(GOOD));
            },
            "a/"),
        broken("a wrong place", zip -> zip.first().place = 5, null),
        broken("the same name twice", zip -> zip.and("a.xml", xml("<b/>")), "a.xml"),
        broken("names that differ in one letter", zip -> zip.and("A.XML", xml("<b/>")), "A.XML"),
        broken("names that differ in a dot", zip -> zip.and("./a.xml", xml("<b/>")), "./a.xml"),
        broken("a way out", zip -> rename(zip, "../a.xml"), "../a.xml"),
        broken("a way out in the middle", zip -> rename(zip, "b/../../a.xml"), "b/../../a.xml"),
        broken("a way out for Windows", zip -> rename(zip, "..\\a.xml"), "../a.xml"),
        broken("a place on the disk", zip -> rename(zip, "/etc/a.xml"), "/etc/a.xml"),
        broken("a place on a drive", zip -> rename(zip, "C:\\a.xml"), "C:/a.xml"),
        broken("a control character", zip -> rename(zip, "a\n.xml"), "a .xml"),
        broken("an empty character", zip -> rename(zip, "a.exe\0.xml"), "a.exe .xml"),
        broken("a folder with content", zip -> rename(zip, "a.xml/"), "a.xml/"),
        Arguments.of(
            "a link",
            changed(zip -> {
              zip.first().system = 3;
              zip.first().rights = links;
            }),
            refused(Why.NOT_ACCEPTED, "a.xml")),
        Arguments.of(
            "a name that isn't UTF-8 although it says so",
            changed(zip -> {
              zip.first().flags = 1 << 11;
              zip.first().name = new byte[] {(byte) 0xff, '.', 'x', 'm', 'l'};
              zip.first().nameInside = zip.first().name;
            }),
            refused(Why.DAMAGED)),
        Arguments.of(
            "a second name of another kind",
            changed(zip -> zip.first().more = secondName("a.exe")),
            refused(Why.DAMAGED, "a.xml")),
        Arguments.of(
            "a way that Java doesn't know",
            changed(zip -> zip.first().way = 9),
            refused(Why.NOT_SCANNABLE, "a.xml")),
        Arguments.of("no files", new InventedZip().bytes(), refused(Why.DAMAGED)),
        Arguments.of("only a folder", zip("a/", new byte[0]), refused(Why.DAMAGED)));
  }

  private static void rename(InventedZip zip, String name) {
    zip.first().name = name.getBytes(UTF_8);
    zip.first().nameInside = zip.first().name;
  }

  private static byte[] secondName(String name) {
    var raw = name.getBytes(UTF_8);
    var out = new ByteArrayOutputStream();
    out.writeBytes(new byte[] {0x75, 0x70, (byte) (raw.length + 5), 0, 1, 0, 0, 0, 0});
    out.writeBytes(raw);
    return out.toByteArray();
  }

  private static byte[] changed(Consumer<InventedZip> change) {
    var zip = InventedZip.of("a.xml", xml(GOOD));
    change.accept(zip);
    return zip.bytes();
  }

  private static Arguments broken(String what, Consumer<InventedZip> change, String inner) {
    return Arguments.of(
        what, changed(change), inner == null ? refused(Why.DAMAGED) : refused(Why.DAMAGED, inner));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("brokenZips")
  void aZipThatSaysTwoThingsIsRefused(String what, byte[] content, String expected) {
    assertThat(check(Kind.ZIP, content)).isEqualTo(expected);
  }

  @Test
  void aZipCanBeWrittenInSeveralWays() {
    assertThat(check(Kind.ZIP, changed(_ -> {}))).isEqualTo("PASSED");
    assertThat(check(Kind.ZIP, changed(zip -> zip.first().isSizeAfter = true))).isEqualTo("PASSED");
    assertThat(check(Kind.ZIP, changed(zip -> zip.first().way = 0))).isEqualTo("PASSED");
    // Two letters of the mark are found in many comments.
    assertThat(check(Kind.ZIP, changed(zip -> zip.comment = "PK PKZIP".getBytes(UTF_8))))
        .isEqualTo("PASSED");
    assertThat(check(Kind.ZIP, changed(zip -> zip.isLong = true))).isEqualTo("PASSED");
    assertThat(check(Kind.ZIP, changed(zip -> zip.comment = "Invented".getBytes(UTF_8))))
        .isEqualTo("PASSED");
    assertThat(check(Kind.ZIP, changed(zip -> zip.first().more = secondName("ä.xml"))))
        .isEqualTo("PASSED");
    assertThat(
            check(
                Kind.ZIP,
                changed(zip -> {
                  rename(zip, "?");
                  zip.first().name = "Zo\u0089.xml".getBytes(ISO_8859_1);
                  zip.first().nameInside = zip.first().name;
                })))
        .isEqualTo("PASSED");
    assertThat(check(Kind.ZIP, InventedZip.of("a/", new byte[0]).and("a/b.xml", xml(GOOD)).bytes()))
        .isEqualTo("PASSED");
  }

  // Limits, over everything together

  private static Limits limits(long bytes, int files, int levels) {
    return new Limits(bytes, files, levels, EnumSet.allOf(Kind.class), DOTS);
  }

  @ParameterizedTest
  @ValueSource(ints = {-1, 0, 1})
  void sizesAreCountedOverAllLevels(int more) throws IOException {
    var export = xml(GOOD);
    var inner = zip("a.xml", export);
    var outer = InventedZip.of("in.zip", inner).and("b.xml", export).bytes();
    var all = inner.length + 2L * export.length;
    assertThat(check(Kind.ZIP, outer, limits(all + more, 100, 3)).startsWith("PASSED"))
        .isEqualTo(more >= 0);
    var attached = pdfWith("a.xml", export);
    assertThat(check(Kind.PDF, attached, limits((long) export.length + more, 100, 3)))
        .isEqualTo(more >= 0 ? "PASSED" : refused(Why.TOO_MUCH, "a.xml"));
  }

  @ParameterizedTest
  @ValueSource(ints = {-1, 0, 1})
  void filesAreCountedOverAllLevels(int more) throws IOException {
    var inner = InventedZip.of("a.xml", xml(GOOD)).and("b.xml", xml(GOOD)).bytes();
    var outer =
        InventedZip.of("in.zip", inner)
            .and("folder/", new byte[0])
            .and("c.pdf", pdfWith("d.xml", xml(GOOD)))
            .bytes();
    assertThat(check(Kind.ZIP, outer, limits(64L << 20, 6 + more, 3)).startsWith("PASSED"))
        .isEqualTo(more >= 0);
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2, 3, 4, 5})
  void levelsAreCounted(int levels) throws IOException {
    var zip = InventedFiles.nestedZip(zip("a.xml", xml(GOOD)), levels - 1);
    assertThat(check(Kind.ZIP, zip).startsWith("PASSED")).isEqualTo(levels <= 3);
    var pdf = InventedFiles.textPdf(ZEBEDEE);
    for (var level = 0; level < levels; level++) {
      pdf = pdfWith("in.pdf", pdf);
    }
    assertThat(check(Kind.PDF, pdf).startsWith("PASSED")).isEqualTo(levels <= 3);
  }

  @Test
  void aHundredLevelsAreRefused() throws IOException {
    assertThat(check(Kind.ZIP, InventedFiles.nestedZip(zip("a.xml", xml(GOOD)), 99)))
        .isEqualTo(refused(Why.TOO_MUCH, "inner.zip"));
  }

  @Test
  void aBombIsStoppedAtTheLimit() throws IOException {
    assertThat(check(Kind.ZIP, InventedFiles.extremeZip(200)))
        .isEqualTo(refused(Why.TOO_MUCH, "export.xml"));
    assertThat(check(Kind.ZIP, InventedFiles.zipOfMany(200))).isEqualTo(refused(Why.TOO_MUCH));
  }

  // Pictures

  private static byte[] png(int width, int height) throws IOException {
    var png = InventedFiles.image(ZEBEDEE, "png");
    java.nio.ByteBuffer.wrap(png).putInt(16, width).putInt(20, height);
    return png;
  }

  @Test
  void aPictureWithTooManyDotsIsRefused() throws IOException {
    assertThat(check(Kind.PNG, png(50_000, 20_000))).isEqualTo("PASSED");
    assertThat(check(Kind.PNG, png(50_000, 20_001))).isEqualTo(refused(Why.TOO_MUCH));
    assertThat(check(Kind.PNG, png(-1, -1))).isEqualTo(refused(Why.TOO_MUCH));
    assertThat(check(Kind.PNG, png(0, 5))).isEqualTo(refused(Why.DAMAGED));
  }

  /** The scan of a form on paper has fewer than other pictures, because a page draws it. */
  @Test
  void howManyDotsAPictureCanHaveComesWithTheQuestion() throws IOException {
    var limits = new Limits(64L << 20, 100, 3, EnumSet.allOf(Kind.class), 150_000_000);
    // A3 at 600 dots an inch.
    assertThat(check(Kind.PNG, png(7016, 9921), limits)).isEqualTo("PASSED");
    assertThat(check(Kind.PNG, png(15_000, 10_000), limits)).isEqualTo("PASSED");
    assertThat(check(Kind.PNG, png(15_000, 10_001), limits)).isEqualTo(refused(Why.TOO_MUCH));
    for (var other : Map.of(Kind.JPG, "jpg", Kind.TIFF, "tiff").entrySet()) {
      var picture = InventedFiles.image(ZEBEDEE, other.getValue());
      assertThat(check(other.getKey(), picture, limits)).isEqualTo("PASSED");
      var few = new Limits(64L << 20, 100, 3, EnumSet.allOf(Kind.class), 1000);
      assertThat(check(other.getKey(), picture, few)).isEqualTo(refused(Why.TOO_MUCH));
    }
  }

  @Test
  void aPictureHasNothingBehindItsEnd() throws IOException {
    var png = InventedFiles.image(ZEBEDEE, "png");
    assertThat(check(Kind.PNG, Arrays.copyOf(png, png.length + 1))).isEqualTo(refused(Why.DAMAGED));
    // Phones write more behind a photo.
    var jpg = InventedFiles.image(ZEBEDEE, "jpg");
    assertThat(check(Kind.JPG, Arrays.copyOf(jpg, jpg.length + 9))).isEqualTo("PASSED");
  }

  @Test
  void pagesThatGoRoundAreRefused() {
    var tiff = java.nio.ByteBuffer.allocate(64).order(java.nio.ByteOrder.LITTLE_ENDIAN);
    // The page has no list of its content here.
    tiff.put(new byte[] {'I', 'I', 42, 0}).putInt(8).putShort((short) 2);
    tiff.putShort((short) 256).putShort((short) 3).putInt(1).putInt(5);
    tiff.putShort((short) 257).putShort((short) 3).putInt(1).putInt(5);
    var round = tiff.duplicate().order(tiff.order());
    assertThat(check(Kind.TIFF, tiff.putInt(0).array().clone())).isEqualTo("PASSED");
    assertThat(check(Kind.TIFF, round.putInt(8).array())).isEqualTo(refused(Why.DAMAGED));
  }

  // PDF

  @Test
  void aPdfHasAnEndAndAPage() throws IOException {
    var pdf = new String(InventedFiles.textPdf(ZEBEDEE), ISO_8859_1);
    assertThat(check(Kind.PDF, (pdf + "\n".repeat(1000)).getBytes(ISO_8859_1))).isEqualTo("PASSED");
    assertThat(check(Kind.PDF, (pdf + "\n".repeat(1024)).getBytes(ISO_8859_1)))
        .isEqualTo(refused(Why.DAMAGED));
    assertThat(check(Kind.PDF, "%PDF-1.7\n%%EOF".getBytes(UTF_8))).isEqualTo(refused(Why.DAMAGED));
    try (var document = new PDDocument()) {
      assertThat(check(Kind.PDF, bytes(document))).isEqualTo(refused(Why.DAMAGED));
    }
  }

  /** Some programs write a line or a mark before it. */
  @Test
  void aPdfCanHaveALittleBeforeIt() throws IOException {
    var pdf = InventedFiles.textPdf(ZEBEDEE);
    for (var before :
        List.of("\n", "\r\n\r\n", "\u00ef\u00bb\u00bf", "@PJL invented\r\n", " ".repeat(1019))) {
      assertThat(check(Kind.PDF, before(before, pdf))).as(before).isEqualTo("PASSED");
      assertThat(check(Kind.ZIP, zip("a.pdf", before(before, pdf)))).as(before).isEqualTo("PASSED");
    }
    for (var before :
        List.of(
            " ".repeat(1020),
            "MZ",
            "MZ\0\0\0 invented",
            "#!/bin/sh\n",
            "\u007fELF\n",
            "<a/>",
            "\n<html>",
            "GIF89a <html>",
            "xPK\u0003\u0004",
            "Rar!\u001a\u0007\n",
            "\u00ff\u00d8\u00ff\n",
            "II*\0\n")) {
      assertThat(check(Kind.PDF, before(before, pdf)))
          .as(before)
          .isEqualTo(refused(Why.WRONG_KIND));
    }
    var cut = InventedFiles.cutOff(pdf);
    assertThat(check(Kind.PDF, before("\n", cut))).isEqualTo(refused(Why.DAMAGED));
    var both = new ByteArrayOutputStream();
    both.writeBytes(before("\n", pdf));
    both.writeBytes(zip("setup.exe", new byte[9]));
    assertThat(check(Kind.PDF, both.toByteArray())).isEqualTo(refused(Why.WRONG_KIND));
  }

  private static byte[] before(String text, byte[] file) {
    var out = new ByteArrayOutputStream();
    out.writeBytes(text.getBytes(ISO_8859_1));
    out.writeBytes(file);
    return out.toByteArray();
  }

  /** What is attached deeper than this would never be found. */
  @Test
  void aPdfWithThingsInThingsEnds() throws IOException {
    for (var levels : List.of(200, 201, 100_000)) {
      String pdf;
      try (var document = Loader.loadPDF(InventedFiles.textPdf(ZEBEDEE))) {
        pdf =
            text(document)
                .replace(
                    "/Type /Catalog",
                    "/Invented " + "[".repeat(levels) + "]".repeat(levels) + " /Type /Catalog");
      }
      assertThat(check(Kind.PDF, withObject(pdf, "")))
          .as("%d", levels)
          .isIn(
              levels == 200
                  ? List.of("PASSED")
                  : levels == 201
                      ? List.of(refused(Why.NOT_SCANNABLE))
                      : List.of(refused(Why.NOT_SCANNABLE), refused(Why.DAMAGED)));
    }
  }

  /** PDFBox goes on without an object that it can't read, and another program may read it. */
  @ParameterizedTest
  @CsvSource({
    "null, PASSED",
    "<< /S /GoTo /D 5 >>, PASSED",
    "<< /S /Launch /D 1.2.3--4 >>, REFUSED DAMAGED",
    "<< /S /Launch /D ) >>, REFUSED DAMAGED",
    "<< /EF ) >>, REFUSED DAMAGED"
  })
  void nothingOfAPdfIsLeftOut(String object, String answer) throws IOException {
    String pdf;
    try (var document = Loader.loadPDF(InventedFiles.textPdf(ZEBEDEE))) {
      pdf = text(document);
    }
    assertThat(check(Kind.PDF, withObject(pdf, "99 0 obj\n" + object + "\nendobj\n")))
        .isEqualTo(answer);
  }

  /** PDFBox writes each of its streams to the disk without the protection, so it counts. */
  @Test
  void aProtectedPdfIsCountedToo() throws IOException {
    try (var document = new PDDocument()) {
      document.addPage(new PDPage());
      var stream = document.getDocument().createCOSStream();
      try (var out = stream.createRawOutputStream()) {
        out.write(new byte[100_000]);
      }
      document.getDocumentCatalog().getCOSObject().setItem(COSName.getPDFName("In"), stream);
      var plain = bytes(document);
      assertThat(check(Kind.PDF, plain, limits(90_000, 100, 3))).isEqualTo("PASSED");
      var policy = new StandardProtectionPolicy("invented", "", new AccessPermission());
      policy.setEncryptionKeyLength(256);
      document.protect(policy);
      var pdf = bytes(document);
      assertThat(check(Kind.PDF, pdf, limits(110_000, 100, 3))).isEqualTo("PASSED");
      assertThat(check(Kind.PDF, pdf, limits(90_000, 100, 3))).isEqualTo(refused(Why.TOO_MUCH));
    }
  }

  /** Whatever is changed in it, there is an answer, and never a wait. */
  @Test
  void aBrokenFileNeverStopsTheCheck() {
    var chance = new java.util.Random(43);
    for (var file : goodFiles().map(all -> (String) all.get()[0]).toList()) {
      var content = InventedFiles.KINDS.get(file).file();
      for (var time = 0; time < 40; time++) {
        var broken = content.clone();
        for (var change = 0; change < 8; change++) {
          broken[chance.nextInt(broken.length)] = (byte) chance.nextInt(256);
        }
        assertThat(check(Kind.ofName(file).orElseThrow(), broken)).matches("PASSED|REFUSED .*");
      }
    }
  }

  // What the program says

  @Test
  void aNameIsCleanedBeforeItIsSaid() {
    var rightToLeft = "\u202egpj.exe";
    assertThat(check(Kind.ZIP, zip(rightToLeft, new byte[1])))
        .isEqualTo(refused(Why.NOT_ACCEPTED, "gpj.exe"));
    assertThat(check(Kind.ZIP, zip("<b>\u200b\u3000x</b>.exe", new byte[1])))
        .isEqualTo(refused(Why.NOT_ACCEPTED, "<b> x</b>.exe"));
    assertThat(check(Kind.ZIP, zip("\u00e4".repeat(300) + ".exe", new byte[1])))
        .isEqualTo(refused(Why.NOT_ACCEPTED, "\u00e4".repeat(196) + ".exe"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "../../etc/passwd PDF PDF 1 1 1 1 1 1 1 - - -",
        "0197E000-0000-7000-8000-0000000000AA PDF PDF 1 1 1 1 1 1 1 - - -",
        "0197e000-0000-7000-8000-0000000000aa EXE PDF 1 1 1 1 1 1 1 - - -",
        "0197e000-0000-7000-8000-0000000000aa PDF  1 1 1 1 1 1 1 - - -",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 0 1 1 1 1 1 1 - - -",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 4294967297 1 1 1 1 1 1 - - -",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 10001 1 1 1 1 1 - - -",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 6 1 1 1 1 - - -",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 1 601 1 1 1 - - -",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 1 1 1 1 - - -",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 1 1 1 1 1 1 - - -",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 1 1 1 0 1 - - -",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 1 1 20001 1 1 - - -",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 1 1 1 50001 1 - - -",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 1 1 1 1 1 - -",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 1 1 1 1 1 - - 1984-03-09",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 1 1 1 1 1 WmViZWRlZQ== - -",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 1 1 1 1 1 - WmViZWRlZQ== -",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 1 1 1 1 1 WmViZWRlZQ== - 1984-02-30",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 1 1 1 1 1 WmViZWRlZQ== - 9/3/1984",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 1 1 1 1 1 Zebedee! - 1984-03-09",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 1 1 1 1 1 /w== - 1984-03-09",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 1 1 1 1 0 - - -",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 1 1 1 1 1000000001 - - -",
        "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 1 1 1"
      })
  void onlyARightQuestionIsAnswered(String line) {
    assertThatThrownBy(() -> Question.of(line))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageNotContainingAny("Zebedee", "1984");
  }

  @Test
  void aNameInAQuestionIsNotEndless() {
    var line = "0197e000-0000-7000-8000-0000000000aa PDF PDF 1 1 1 1 1 1 1 %s - 1984-03-09";
    var longest = Base64.getEncoder().encodeToString("\u00e4".repeat(200).getBytes(UTF_8));
    assertThat(Question.of(line.formatted(longest)).wanted()).isNotNull();
    var more = Base64.getEncoder().encodeToString("\u00e4".repeat(201).getBytes(UTF_8));
    assertThatThrownBy(() -> Question.of(line.formatted(more)))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
