package com.filesacross.transfers.files;

import static com.filesacross.transfers.files.InventedPatient.OTHER;
import static com.filesacross.transfers.files.InventedPatient.ZEBEDEE;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

import com.filesacross.transfers.files.InventedFiles.Look;
import com.filesacross.transfers.files.TrialReading.Found;
import com.filesacross.transfers.files.TrialReading.Limits;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.zip.CRC32;
import java.util.zip.ZipInputStream;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Each invented file gives the result that the report of Story 4.1 names. */
class InventedFilesTest {

  /** Small, so that the test of a limit stays quick. */
  private static final Limits SMALL = new Limits(50 << 20, 100, 3);

  @TempDir Path folder;

  @ParameterizedTest
  @CsvSource({
    "letter.pdf, BOTH",
    "scan.pdf, NO_TEXT",
    "protected.pdf, PASSWORD",
    "photo.png, NO_TEXT",
    "photo.jpg, NO_TEXT",
    "photo.tiff, NO_TEXT",
    "export.xml, BOTH",
    "protected.zip, PASSWORD",
    "common-password.zip, PASSWORD",
    "damaged.pdf, DAMAGED",
    "damaged.zip, DAMAGED",
    "extreme.zip, TOO_MUCH",
    "virus-test-protected.zip, PASSWORD",
  })
  void aSingleFile(String name, Found expected) throws IOException {
    assertThat(read(name, made(name))).containsExactly(entry(name, expected));
  }

  @Test
  void everyFileInsideAZipHasItsOwnResult() throws IOException {
    assertThat(read("plain.zip", made("plain.zip")))
        .containsOnly(
            entry("plain.zip/export.xml", Found.BOTH),
            entry("plain.zip/letters/letter.pdf", Found.BOTH),
            entry("plain.zip/letters/scan.pdf", Found.NO_TEXT));
    assertThat(read("nested.zip", made("nested.zip")))
        .containsEntry("nested.zip/inner.zip/inner.zip/export.xml", Found.BOTH)
        .hasSize(3);
  }

  /** The reason for our own look at the end of the file. */
  @Test
  void theLibraryRepairsACutOffPdfAndSaysNothing() throws IOException {
    try (PDDocument repaired = Loader.loadPDF(made("damaged.pdf"))) {
      assertThat(new PDFTextStripper().getText(repaired)).contains(ZEBEDEE.name(), "09/03/1984");
    }
  }

  @Test
  void oneDamagedFileDoesNotEndTheReadingOfAZip() throws IOException {
    Map<String, byte[]> files = new LinkedHashMap<>();
    files.put("cut.xml", made("export.xml"));
    files.put("wrong.pdf", pdfThatStopsTheLibrary());
    files.put("whole.xml", made("export.xml"));
    byte[] zip = InventedFiles.zip(files);
    // The directory at the end now names fewer bytes for the first file than it has.
    ByteBuffer bytes = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN);
    int size = bytes.getInt(zip.length - 22 + 16) + 20;
    bytes.putInt(size, bytes.getInt(size) - 50);
    assertThat(read("some.zip", zip))
        .containsOnly(
            entry("some.zip/cut.xml", Found.DAMAGED),
            entry("some.zip/wrong.pdf", Found.DAMAGED),
            entry("some.zip/whole.xml", Found.BOTH));
  }

  /** Says that it is encrypted, but not how. The library then fails as if it had a fault itself. */
  private static byte[] pdfThatStopsTheLibrary() {
    List<String> objects =
        List.of(
            "1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj\n",
            "2 0 obj<</Type/Pages/Kids[]/Count 0>>endobj\n",
            "3 0 obj<</Filter/Standard/V 2/R 3/Length 128/P 0>>endobj\n");
    StringBuilder pdf = new StringBuilder("%PDF-1.6\n");
    StringBuilder places = new StringBuilder("xref\n0 4\n0000000000 65535 f \n");
    for (String object : objects) {
      places.append("%010d 00000 n \n".formatted(pdf.length()));
      pdf.append(object);
    }
    int start = pdf.length();
    pdf.append(places)
        .append("trailer\n<</Size 4/Root 1 0 R/Encrypt 3 0 R/ID[<00><00>]>>\nstartxref\n")
        .append(start)
        .append("\n%%EOF\n");
    byte[] file = pdf.toString().getBytes(UTF_8);
    assertThatThrownBy(() -> Loader.loadPDF(file)).isInstanceOf(RuntimeException.class);
    return file;
  }

  @Test
  void anotherPatientIsNotFound() throws IOException {
    assertThat(read("letter.pdf", InventedFiles.textPdf(OTHER)))
        .containsExactly(entry("letter.pdf", Found.NOT_BOTH));
    assertThat(read("export.xml", InventedFiles.xmlExport(OTHER, new byte[0])))
        .containsExactly(entry("export.xml", Found.NOT_BOTH));
  }

  @Test
  void theLimitsHoldForEverythingInsideTogether() throws IOException {
    byte[] small = InventedFiles.zip(Map.of("a.xml", new byte[0]));
    assertThat(read("levels.zip", InventedFiles.nestedZip(small, 2))).hasSize(1);
    assertThat(read("levels.zip", InventedFiles.nestedZip(small, 3)))
        .containsExactly(entry("levels.zip", Found.TOO_MUCH));
    assertThat(read("many.zip", InventedFiles.zipOfMany(100))).hasSize(100);
    assertThat(read("many.zip", InventedFiles.zipOfMany(101)))
        .containsExactly(entry("many.zip", Found.TOO_MUCH));
    byte[] thirty = InventedFiles.extremeZip(30);
    assertThat(read("bytes.zip", InventedFiles.zip(Map.of("1.zip", thirty, "2.zip", thirty))))
        .containsExactly(entry("bytes.zip", Found.TOO_MUCH));
    assertThat(InventedFiles.extremeZip(200).length).isLessThan(300_000);
  }

  /** The kinds of the measurement by hand, but small. */
  @Test
  void theMakerOfLargeFilesMakesFilesThatCanBeRead() throws IOException {
    ByteArrayOutputStream scans = new ByteArrayOutputStream();
    BigFiles.scannedPdf(scans, 3, 1_000, "");
    assertThat(read("scans.pdf", scans.toByteArray())).containsValue(Found.BOTH);
    ByteArrayOutputStream text = new ByteArrayOutputStream();
    BigFiles.textPdf(text, 3);
    assertThat(read("text.pdf", text.toByteArray())).containsValue(Found.BOTH);
    ByteArrayOutputStream zip = new ByteArrayOutputStream();
    BigFiles.zip(zip, 3, 1_000);
    assertThat(read("files.zip", zip.toByteArray())).hasSize(3).containsValue(Found.BOTH);
  }

  @Test
  void aPageWithFarTooMuchTextIsNotSearched() throws IOException {
    ByteArrayOutputStream page = new ByteArrayOutputStream();
    BigFiles.onePagePdf(page, 1);
    assertThat(page.size()).isLessThan(20_000);
    assertThat(read("page.pdf", page.toByteArray())).containsValue(Found.NOT_SEARCHED);
  }

  @Test
  void aPdfWithFarTooManyPagesIsNotSearched() throws IOException {
    ByteArrayOutputStream pages = new ByteArrayOutputStream();
    BigFiles.scannedPdf(pages, 20_000, 1, "");
    assertThat(read("pages.pdf", pages.toByteArray())).containsValue(Found.NOT_SEARCHED);
  }

  @Test
  void aReferenceToAnotherFileIsNotFollowed() throws IOException {
    Path secret = Files.writeString(folder.resolve("secret"), ZEBEDEE.name() + " 1984-03-09");
    byte[] xml = InventedFiles.xmlWithOutsideReference(secret.toUri().toString());
    assertThat(read("export.xml", xml).get("export.xml")).isNotEqualTo(Found.BOTH);
  }

  @Test
  void theProtectedZipHidesItsContent() throws IOException {
    byte[] content = "invented".getBytes(UTF_8);
    byte[] zip = InventedFiles.protectedZip("a.txt", content, InventedFiles.PASSWORD);
    assertThat(new String(zip, UTF_8))
        .startsWith("PK")
        .contains("a.txt")
        .doesNotContain("invented");
    assertThat(zip).hasSize(30 + 5 + 12 + content.length + 46 + 5 + 22);
    assertThat(opened(zip, InventedFiles.PASSWORD)).isEqualTo(content);
    assertThat(opened(zip, "wrong")).isNotEqualTo(content);
  }

  @ParameterizedTest
  @CsvSource({
    "protected.zip, " + InventedFiles.PASSWORD,
    "common-password.zip, password",
    "virus-test-protected.zip, " + InventedFiles.PASSWORD
  })
  void eachProtectedZipOpensOnlyWithItsPassword(String name, String password) throws IOException {
    byte[] zip = made(name);
    byte[] content = opened(zip, password);
    if (name.startsWith("virus")) {
      assertThat(content).isEqualTo(InventedFiles.virusTest());
    } else {
      assertThat(read("letter.pdf", content)).containsValue(Found.BOTH);
    }
    // The sum that the ZIP names for its content.
    int expected = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN).getInt(14);
    assertThat((int) sum(content)).isEqualTo(expected);
    assertThat((int) sum(opened(zip, "wrong"))).isNotEqualTo(expected);
  }

  /** Opens the only file of a ZIP with the old protection, written from its description. */
  private static byte[] opened(byte[] zip, String password) {
    ByteBuffer header = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN);
    int from = 30 + header.getShort(26) + header.getShort(28);
    byte[] secret = Arrays.copyOfRange(zip, from, from + header.getInt(18));
    int[] keys = {0x12345678, 0x23456789, 0x34567890};
    for (char one : password.toCharArray()) {
      next(keys, one);
    }
    byte[] plain = new byte[secret.length];
    for (int at = 0; at < secret.length; at++) {
      int mixed = (keys[2] | 2) & 0xffff;
      plain[at] = (byte) (secret[at] ^ (((mixed * (mixed ^ 1)) >> 8) & 0xff));
      next(keys, plain[at] & 0xff);
    }
    return Arrays.copyOfRange(plain, 12, plain.length);
  }

  private static void next(int[] keys, int plain) {
    keys[0] = CRC_TABLE[(keys[0] ^ plain) & 0xff] ^ (keys[0] >>> 8);
    keys[1] = (keys[1] + (keys[0] & 0xff)) * 0x08088405 + 1;
    keys[2] = CRC_TABLE[(keys[2] ^ (keys[1] >>> 24)) & 0xff] ^ (keys[2] >>> 8);
  }

  private static final int[] CRC_TABLE = IntStream.range(0, 256).map(value -> crc(value)).toArray();

  private static int crc(int value) {
    int rest = value;
    for (int bit = 0; bit < 8; bit++) {
      rest = (rest >>> 1) ^ (0xedb88320 & -(rest & 1));
    }
    return rest;
  }

  private static long sum(byte[] content) {
    CRC32 sum = new CRC32();
    sum.update(content);
    return sum.getValue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"photo.png", "photo.jpg", "photo.tiff"})
  void picturesAreRealPictures(String name) throws IOException {
    Path file = Files.write(folder.resolve(name), made(name));
    assertThat(ImageIO.read(file.toFile()).getWidth()).isEqualTo(1240);
  }

  @Test
  void theVirusTestIsTheOneThatScannersKnow() throws IOException {
    byte[] text = made("virus-test.txt");
    assertThat(text).hasSize(68);
    assertThat(sum(text)).isEqualTo(0x6851cf3cL);
    try (var zip = new ZipInputStream(new ByteArrayInputStream(made("virus-test.zip")))) {
      assertThat(zip.getNextEntry().getName()).isEqualTo("virus-test.txt");
      assertThat(zip.readAllBytes()).isEqualTo(text);
      assertThat(zip.getNextEntry()).isNull();
    }
  }

  @Test
  void lettersForTheTrialWithATextReader() throws IOException {
    assertThat(InventedFiles.writeLetters(folder.resolve("letters")))
        .hasSize(24)
        .contains("clean-1-other.pdf", "faint-2-patient.pdf", "crooked-8-patient.pdf");
    Path one = folder.resolve("letters/crooked-8-patient.pdf");
    assertThat(read("scan.pdf", Files.readAllBytes(one)))
        .containsExactly(entry("scan.pdf", Found.NO_TEXT));
  }

  @Test
  void eachLetterIsAboutWhomItsNameSaysAndLooksAsItSays() throws IOException {
    InventedFiles.writeLetters(folder);
    for (Look look : Look.values()) {
      String kind = look.name().toLowerCase(Locale.ROOT);
      for (int number = 1; number <= 8; number++) {
        boolean wanted = number % 2 == 0;
        String name = kind + "-" + number + (wanted ? "-patient.pdf" : "-other.pdf");
        BufferedImage page = page(Files.readAllBytes(folder.resolve(name)));
        InventedPatient right = wanted ? ZEBEDEE : OTHER;
        InventedPatient wrong = wanted ? OTHER : ZEBEDEE;
        assertThat(points(page))
            .as(name)
            .isEqualTo(points(page(InventedFiles.scannedPdf(right, look, number))))
            .isNotEqualTo(points(page(InventedFiles.scannedPdf(wrong, look, number))));
        // Dark letters, pale letters, and letters that leave their line.
        assertThat(dark(page, NAME_LINE) > 200).as(name).isEqualTo(look != Look.FAINT);
        assertThat(dark(page, BETWEEN_LINES) > 200).as(name).isEqualTo(look == Look.CROOKED);
      }
    }
  }

  /** Rows of the picture: the letters of the third line, and the gap below its longest letters. */
  private static final int[] NAME_LINE = {318, 340};

  private static final int[] BETWEEN_LINES = {352, 370};

  private static BufferedImage page(byte[] pdf) throws IOException {
    try (PDDocument document = Loader.loadPDF(pdf)) {
      PDResources resources = document.getPage(0).getResources();
      COSName picture = resources.getXObjectNames().iterator().next();
      return ((PDImageXObject) resources.getXObject(picture)).getImage();
    }
  }

  private static int[] points(BufferedImage page) {
    return page.getRGB(0, 0, page.getWidth(), page.getHeight(), null, 0, page.getWidth());
  }

  /** How many points are as dark as ink. Single ones are dust. */
  private static long dark(BufferedImage page, int[] rows) {
    int width = page.getWidth();
    return Arrays.stream(page.getRGB(0, rows[0], width, rows[1] - rows[0], null, 0, width))
        .filter(point -> (point & 0xff) < 60)
        .count();
  }

  private static byte[] made(String name) {
    return InventedFiles.KINDS.get(name).file();
  }

  private Map<String, Found> read(String name, byte[] content) throws IOException {
    Path unpacked = Files.createDirectories(folder.resolve("unpacked"));
    Path file = Files.write(folder.resolve(name), content);
    Map<String, Found> found = TrialReading.read(file, ZEBEDEE, SMALL, unpacked);
    try (var left = Files.list(unpacked)) {
      assertThat(left).as("nothing unpacked stays behind").isEmpty();
    }
    return found;
  }
}
