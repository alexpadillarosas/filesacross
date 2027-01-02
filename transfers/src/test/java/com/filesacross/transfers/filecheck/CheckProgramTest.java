package com.filesacross.transfers.filecheck;

import static com.filesacross.transfers.files.InventedPatient.OTHER;
import static com.filesacross.transfers.files.InventedPatient.ZEBEDEE;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.transfers.files.InventedFiles;
import com.filesacross.transfers.files.InventedPatient;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The check as a program of its own, as the server starts it. What the system adds to it, as no
 * network, is tested with the release.
 */
class CheckProgramTest {

  private static final String ALL = "PDF,PNG,JPG,TIFF,XML,ZIP";

  @TempDir Path folder;

  private record Ended(int code, String said, String complained) {}

  private Ended run(String line, String... options) throws IOException, InterruptedException {
    return run(new ArrayList<>(), line, options);
  }

  /** No file that it writes can be longer than one block, as when the disk is full. */
  private Ended runWithSmallFiles(String line) throws IOException, InterruptedException {
    // The signal would end it, and a full disk gives an error instead.
    return run(
        new ArrayList<>(List.of("bash", "-c", "trap '' XFSZ; ulimit -f 1; exec \"$@\"", "bash")),
        line);
  }

  private Ended run(List<String> command, String line, String... options)
      throws IOException, InterruptedException {
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.addAll(List.of(options));
    command.addAll(
        List.of(
            "-Djava.io.tmpdir=" + folder,
            "-cp",
            System.getProperty("java.class.path"),
            CheckProgram.class.getName(),
            folder.toString()));
    var said = Files.createTempFile("said", null);
    var complained = Files.createTempFile("complained", null);
    try {
      var process =
          new ProcessBuilder(command)
              .redirectOutput(said.toFile())
              .redirectError(complained.toFile())
              .start();
      try (var in = process.getOutputStream()) {
        in.write(line.getBytes(UTF_8));
      }
      if (!process.waitFor(60, TimeUnit.SECONDS)) {
        process.destroyForcibly();
        throw new IllegalStateException("The program never ended");
      }
      return new Ended(process.exitValue(), Files.readString(said), Files.readString(complained));
    } finally {
      Files.delete(said);
      Files.delete(complained);
    }
  }

  private String put(byte[] content) throws IOException {
    var name = UUID.randomUUID().toString();
    Files.write(folder.resolve(name), content);
    return name;
  }

  @Test
  void itAnswersInOneLine() throws Exception {
    var good = put(InventedFiles.plainZip(ZEBEDEE));
    assertThat(
            run("%s ZIP %s 100000000 100 3 60 20000 50000 1000000000 - - -\n".formatted(good, ALL)))
        .isEqualTo(new Ended(0, "STARTED\nPASSED\n", ""));
    var bad = put(InventedFiles.zip(java.util.Map.of("setup.exe", new byte[3])));
    assertThat(
            run("%s ZIP %s 100000000 100 3 60 20000 50000 1000000000 - - -\n".formatted(bad, ALL)))
        .isEqualTo(new Ended(0, "STARTED\nREFUSED NOT_ACCEPTED c2V0dXAuZXhl\n", ""));
  }

  /** 20,000 pages and 50,000 letters, as the settings say at first. */
  private static String comparing(String file, String kind, InventedPatient patient) {
    return "%s %s %s 1000000000 100 3 60 20000 50000 1000000000 %s - %s\n"
        .formatted(
            file,
            kind,
            ALL,
            java.util.Base64.getEncoder().encodeToString(patient.name().getBytes(UTF_8)),
            patient.birth());
  }

  @Test
  void itSaysWhatCameOfTheComparisonAndNothingElse() throws Exception {
    var letter = put(InventedFiles.textPdf(ZEBEDEE));
    assertThat(run(comparing(letter, "PDF", ZEBEDEE)))
        .isEqualTo(new Ended(0, "STARTED\nPASSED MATCHED\n", ""));
    assertThat(run(comparing(letter, "PDF", OTHER)))
        .isEqualTo(new Ended(0, "STARTED\nPASSED NOT_FOUND\n", ""));
    var export =
        put(
            InventedFiles.zip(
                java.util.Map.of(
                    "Zebedee Quillfeather.xml",
                    InventedFiles.xmlExport(ZEBEDEE, InventedFiles.textPdf(ZEBEDEE)))));
    assertThat(run(comparing(export, "ZIP", OTHER)))
        .isEqualTo(new Ended(0, "STARTED\nREFUSED OTHER_PERSON\n", ""));
  }

  /**
   * SEARCH_FAILS, with the real memory. Either it is found before, or the search ends by itself:
   * the program never dies of it.
   */
  @Test
  void aCrowdedPageFitsIntoTheMemory() throws Exception {
    var memory = memory();
    for (var letters : List.of(49_000, 400_000)) {
      var line = "Invented words that fill a page. ".repeat(3);
      var page = (line + "\n").repeat(letters / line.length());
      var file = put(FileComparisonTest.pdf(page, "Zebedee Quillfeather 9 March 1984"));
      assertThat(run(comparing(file, "PDF", ZEBEDEE), memory).said())
          .isEqualTo("STARTED\nPASSED " + (letters > 50_000 ? "NOT_FOUND" : "MATCHED") + "\n");
    }
  }

  /** The longest names that can be typed, in letters that need the most room. */
  @Test
  void theLongestNamesFitIntoTheQuestion() throws Exception {
    var letter = put(InventedFiles.textPdf(ZEBEDEE));
    var name =
        java.util.Base64.getEncoder().encodeToString("\ud840\udc00".repeat(200).getBytes(UTF_8));
    var line =
        "%s PDF %s 4294967296 10000 5 600 20000 50000 1000000000 %s %s 1984-03-09\n"
            .formatted(letter, ALL, name, name);
    assertThat(run(line)).isEqualTo(new Ended(0, "STARTED\nPASSED NOT_FOUND\n", ""));
  }

  /** The rules found it to be right before, so a person looks at it. */
  @Test
  void aSearchThatNeedsTooMuchMemoryIsNoEnd() throws Exception {
    var large = put(drawing("(" + "x".repeat(40_000_000) + ") Tj"));
    assertThat(run(comparing(large, "PDF", ZEBEDEE), "-Xmx32m"))
        .isEqualTo(new Ended(0, "STARTED\nPASSED NOT_FOUND\n", ""));
    // PDFBox doesn't draw what is nested too deeply, so nothing stands on this page.
    var deep = put(drawing("[".repeat(1_000_000)));
    assertThat(run(comparing(deep, "PDF", ZEBEDEE), memory()))
        .isEqualTo(new Ended(0, "STARTED\nPASSED NOT_READABLE\n", ""));
  }

  private static byte[] drawing(String operators) throws IOException {
    try (var document = new org.apache.pdfbox.pdmodel.PDDocument()) {
      var page = new org.apache.pdfbox.pdmodel.PDPage();
      document.addPage(page);
      var content = new org.apache.pdfbox.pdmodel.common.PDStream(document);
      try (var out = content.createOutputStream(org.apache.pdfbox.cos.COSName.FLATE_DECODE)) {
        out.write(operators.getBytes(UTF_8));
      }
      page.setContents(content);
      var out = new java.io.ByteArrayOutputStream();
      document.save(out);
      return out.toByteArray();
    }
  }

  /** PDFBox writes to a log what it doesn't understand, with words of the file. */
  @Test
  void nothingOfAFileIsInALog() throws Exception {
    var text =
        new String(InventedFiles.textPdf(ZEBEDEE), java.nio.charset.StandardCharsets.ISO_8859_1);
    var odd =
        text.replace("startxref", "startxref 99999 Quillfeather ")
            .replace("/Type /Catalog", "/Type /Catalog /Invented Quillfeather");
    var file = put(odd.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
    var ended =
        run("%s PDF %s 100000000 100 3 60 20000 50000 1000000000 - - -\n".formatted(file, ALL));
    assertThat(ended.complained()).isEmpty();
    assertThat(ended.said()).matches("STARTED\n(PASSED|REFUSED [A-Z_]+)\n");
    // And there is something to keep out: with a log, it gets these words.
    var heard = new java.io.StringWriter();
    var log = java.util.logging.Logger.getLogger("");
    var listener =
        new java.util.logging.Handler() {
          @Override
          public void publish(java.util.logging.LogRecord line) {
            heard.write(line.getMessage() + "\n");
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };
    log.addHandler(listener);
    try (var _ = org.apache.pdfbox.Loader.loadPDF(folder.resolve(file).toFile(), "", null, null)) {
      // only for what it writes
    } catch (IOException _) {
      // the same
    } finally {
      log.removeHandler(listener);
    }
    assertThat(heard.toString()).contains("Quillfeather");
  }

  @Test
  void itSaysWhenItsTimeIsOver() throws Exception {
    var file = put(InventedFiles.extremeZip(2_000));
    var ended =
        run("%s ZIP %s 4294967296 100 3 1 20000 50000 1000000000 - - -\n".formatted(file, ALL));
    assertThat(ended).isEqualTo(new Ended(0, "STARTED\nTIME_OVER\n", ""));
  }

  /** It began, so this is about the file. */
  @Test
  void itEndsWithoutAnAnswerWhenItNeedsTooMuchMemory() throws Exception {
    var pdf = put(manyObjects(200_000));
    var ended =
        run(
            "%s PDF %s 100000000 100 3 60 20000 50000 1000000000 - - -\n".formatted(pdf, ALL),
            "-Xmx12m");
    assertThat(ended.code()).isNotZero();
    assertThat(ended.said()).isEqualTo("STARTED\n");
    assertThat(ended.complained()).isEmpty();
  }

  private static byte[] manyObjects(int count) throws IOException {
    try (var document = new org.apache.pdfbox.pdmodel.PDDocument()) {
      document.addPage(new org.apache.pdfbox.pdmodel.PDPage());
      var all = new org.apache.pdfbox.cos.COSArray();
      for (var at = 0; at < count; at++) {
        var one = new org.apache.pdfbox.cos.COSDictionary();
        one.setInt("N", at);
        one.setDirect(false);
        all.add(one);
      }
      document
          .getDocumentCatalog()
          .getCOSObject()
          .setItem(org.apache.pdfbox.cos.COSName.getPDFName("All"), all);
      var out = new java.io.ByteArrayOutputStream();
      document.save(out);
      return out.toByteArray();
    }
  }

  /** Java keeps an attribute in the memory as one piece. It would be the same each time. */
  @Test
  void anAttributeThatDoesNotFitIsTooMuch() throws Exception {
    var file = put(("<a b='" + "x ".repeat(30_000_000) + "'/>").getBytes(UTF_8));
    assertThat(
            run(
                    "%s XML %s 100000000 100 3 60 20000 50000 1000000000 - - -\n"
                        .formatted(file, ALL),
                    "-Xmx32m")
                .said())
        .isEqualTo("STARTED\nREFUSED TOO_MUCH\n");
  }

  /** What the unit gives it (infra/server/bin/check-one). */
  private static String[] memory() throws IOException {
    var starter = Files.readString(Path.of("../infra/server/bin/check-one"));
    var memory =
        java.util.regex.Pattern.compile("-X(?:mx\\d+m|X:Max\\w+Size=\\d+m)")
            .matcher(starter)
            .results()
            .map(java.util.regex.MatchResult::group)
            .toArray(String[]::new);
    assertThat(memory).hasSize(3);
    return memory;
  }

  /** The real limits of the unit, with a document of 50 MB as text (infra/server/bin/check-one). */
  @Test
  void aLargeDocumentInAnXmlNeedsLittleMemory() throws Exception {
    var memory = memory();
    var pdf = new byte[50 << 20];
    var small = InventedFiles.textPdf(ZEBEDEE);
    // Its beginning and its end are right, and in between stands a comment.
    var end = new String(small, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf('\n') + 1;
    System.arraycopy(small, 0, pdf, 0, end);
    java.util.Arrays.fill(pdf, end, pdf.length - small.length + end, (byte) '\n');
    System.arraycopy(small, end, pdf, pdf.length - small.length + end, small.length - end);
    var text = java.util.Base64.getEncoder().encodeToString(pdf);
    var inText = put(("<a><b><![CDATA[" + text + "]]></b></a>").getBytes(UTF_8));
    assertThat(
            run(
                    "%s XML %s 1000000000 100 3 60 20000 50000 1000000000 - - -\n"
                        .formatted(inText, ALL),
                    memory)
                .said())
        .isEqualTo("STARTED\nPASSED\n");
    var inAttribute = put(("<a b='" + text + "'/>").getBytes(UTF_8));
    assertThat(
            run(
                    "%s XML %s 1000000000 100 3 60 20000 50000 1000000000 - - -\n"
                        .formatted(inAttribute, ALL),
                    memory)
                .said())
        .isEqualTo("STARTED\nREFUSED TOO_MUCH\n");
  }

  /** Our own disk is full. That says nothing about the file, so there is no answer. */
  @Test
  void aFullDiskIsNotTheFaultOfTheFile() throws Exception {
    var pdf = put(InventedFiles.plainZip(ZEBEDEE));
    var line = "%s ZIP %s 1000000000 100 3 60 20000 50000 1000000000 - - -\n".formatted(pdf, ALL);
    assertThat(runWithSmallFiles(line).said()).isEqualTo("STARTED\n");
  }

  @Test
  void itSaysNothingWithoutARightQuestionOrItsFile() throws Exception {
    var outside = Files.write(folder.resolve("outside"), InventedFiles.textPdf(ZEBEDEE));
    var link = UUID.randomUUID().toString();
    Files.createSymbolicLink(folder.resolve(link), outside);
    for (var line :
        List.of(
            "",
            "\n",
            "outside PDF PDF 100000000 100 3 60 20000 50000 1000000000 - - -\n",
            "%s PDF PDF 100000000 100 3 60 20000 50000 1000000000 - - -\n".formatted(link),
            "%s PDF PDF 100000000 100 3 60 20000 50000 1000000000 - - -\n"
                .formatted(UUID.randomUUID()),
            "x".repeat(2700) + "\n")) {
      var ended = run(line);
      assertThat(ended.code()).as(line).isNotZero();
      // With a right question it begins, and then finds no file.
      var isRight = line.length() > 36 && line.charAt(8) == '-';
      assertThat(ended.said()).as(line).isEqualTo(isRight ? "STARTED\n" : "");
      assertThat(ended.complained()).as(line).isEmpty();
    }
  }
}
