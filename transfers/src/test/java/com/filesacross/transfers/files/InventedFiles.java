package com.filesacross.transfers.files;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.filesacross.transfers.filecheck.OwnFonts;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;

/**
 * Makes the invented files of the tests, each time anew. No real file was ever a model for them,
 * and nothing here is a form of a real program.
 *
 * <p>As a program, for tests by hand (infra/upload-test): a name writes that file to the standard
 * output, and "letters" with a folder writes scanned letters into it.
 */
public final class InventedFiles {

  /** How a letter came out of the scanner. Nobody's handwriting can be made here. */
  enum Look {
    CLEAN,
    FAINT,
    CROOKED
  }

  public static final String PASSWORD = "only zebedee and the test know";

  private static final DateTimeFormatter AUSTRALIAN = DateTimeFormatter.ofPattern("dd/MM/yyyy");

  static {
    OwnFonts.use();
  }

  private InventedFiles() {}

  /** One of every kind that a scanner has to answer for, by file name. */
  public static final Map<String, Maker> KINDS = kinds();

  private static Map<String, Maker> kinds() {
    InventedPatient patient = InventedPatient.ZEBEDEE;
    Map<String, Maker> kinds = new LinkedHashMap<>();
    kinds.put("letter.pdf", () -> textPdf(patient));
    kinds.put("scan.pdf", () -> scannedPdf(patient));
    kinds.put("protected.pdf", () -> protectedPdf(patient));
    kinds.put("photo.png", () -> image(patient, "png"));
    kinds.put("photo.jpg", () -> image(patient, "jpg"));
    kinds.put("photo.tiff", () -> image(patient, "tiff"));
    kinds.put("export.xml", () -> xmlExport(patient, textPdf(patient)));
    kinds.put("plain.zip", () -> plainZip(patient));
    kinds.put("nested.zip", () -> nestedZip(plainZip(patient), 2));
    kinds.put("protected.zip", () -> protectedZip("letter.pdf", textPdf(patient), PASSWORD));
    kinds.put(
        "common-password.zip", () -> protectedZip("letter.pdf", textPdf(patient), "password"));
    kinds.put("damaged.pdf", () -> cutOff(textPdf(patient)));
    kinds.put("damaged.zip", () -> cutOff(plainZip(patient)));
    kinds.put("extreme.zip", () -> extremeZip(200));
    kinds.put("virus-test.txt", InventedFiles::virusTest);
    kinds.put("virus-test.zip", () -> zip(Map.of("virus-test.txt", virusTest())));
    kinds.put(
        "virus-test-protected.zip", () -> protectedZip("virus-test.txt", virusTest(), PASSWORD));
    return kinds;
  }

  public static byte[] textPdf(InventedPatient patient) throws IOException {
    try (PDDocument document = new PDDocument()) {
      addTextPage(document, patient);
      return bytes(document);
    }
  }

  /** Opens only with the password. */
  public static byte[] protectedPdf(InventedPatient patient) throws IOException {
    try (PDDocument document = new PDDocument()) {
      addTextPage(document, patient);
      StandardProtectionPolicy policy =
          new StandardProtectionPolicy(PASSWORD, PASSWORD, new AccessPermission());
      policy.setEncryptionKeyLength(256);
      document.protect(policy);
      return bytes(document);
    }
  }

  /** A page that is only a picture, as scanners make it. */
  public static byte[] scannedPdf(InventedPatient patient) throws IOException {
    return scannedPdf(patient, Look.CLEAN, 1);
  }

  static byte[] scannedPdf(InventedPatient patient, Look look, long seed) throws IOException {
    try (PDDocument document = new PDDocument()) {
      PDPage page = new PDPage(PDRectangle.A4);
      document.addPage(page);
      try (PDPageContentStream content = new PDPageContentStream(document, page)) {
        content.drawImage(
            JPEGFactory.createFromImage(document, scan(patient, look, seed), 0.7f),
            0,
            0,
            page.getMediaBox().getWidth(),
            page.getMediaBox().getHeight());
      }
      return bytes(document);
    }
  }

  /**
   * @param format png, jpg or tiff
   */
  public static byte[] image(InventedPatient patient, String format) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    if (!ImageIO.write(scan(patient, Look.CLEAN, 1), format, out)) {
      throw new IOException("This Java can't write " + format);
    }
    return out.toByteArray();
  }

  /** An invented form, with a file inside as text. Real exports will look different. */
  public static byte[] xmlExport(InventedPatient patient, byte[] attachment) {
    return """
    <?xml version="1.0" encoding="UTF-8"?>
    <inventedExport version="1">
      <patient>
        <name>%s</name>
        <dateOfBirth>%s</dateOfBirth>
      </patient>
      <attachment fileName="letter.pdf" encoding="base64">%s</attachment>
    </inventedExport>
    """
        .formatted(patient.name(), patient.birth(), Base64.getEncoder().encodeToString(attachment))
        .getBytes(UTF_8);
  }

  /** Asks its reader to put the contents of another file into it. */
  public static byte[] xmlWithOutsideReference(String address) {
    return """
    <?xml version="1.0" encoding="UTF-8"?>
    <!DOCTYPE inventedExport [<!ENTITY outside SYSTEM "%s">]>
    <inventedExport version="1"><patient><name>&outside;</name></patient></inventedExport>
    """
        .formatted(address)
        .getBytes(UTF_8);
  }

  public static byte[] plainZip(InventedPatient patient) throws IOException {
    Map<String, byte[]> files = new LinkedHashMap<>();
    files.put("export.xml", xmlExport(patient, textPdf(patient)));
    files.put("letters/letter.pdf", textPdf(patient));
    files.put("letters/scan.pdf", scannedPdf(patient));
    return zip(files);
  }

  /**
   * @param levels how many ZIPs are around the given one
   */
  public static byte[] nestedZip(byte[] inner, int levels) throws IOException {
    byte[] nested = inner;
    for (int level = 0; level < levels; level++) {
      nested = zip(Map.of("inner.zip", nested));
    }
    return nested;
  }

  public static byte[] zip(Map<String, byte[]> files) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(out)) {
      for (Map.Entry<String, byte[]> file : files.entrySet()) {
        zip.putNextEntry(new ZipEntry(file.getKey()));
        zip.write(file.getValue());
        zip.closeEntry();
      }
    }
    return out.toByteArray();
  }

  /** Some kilobytes for each megabyte that comes out: about 1,000 times smaller. */
  public static byte[] extremeZip(int megabytes) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(out)) {
      zip.putNextEntry(new ZipEntry("export.xml"));
      byte[] megabyte = new byte[1 << 20];
      Arrays.fill(megabyte, (byte) ' ');
      for (int written = 0; written < megabytes; written++) {
        zip.write(megabyte);
      }
      zip.closeEntry();
    }
    return out.toByteArray();
  }

  public static byte[] zipOfMany(int files) throws IOException {
    Map<String, byte[]> empty = new LinkedHashMap<>();
    for (int file = 0; file < files; file++) {
      empty.put("empty-" + file + ".xml", new byte[0]);
    }
    return zip(empty);
  }

  /** The old protection of ZIP files, which every program knows and Java can't write. */
  public static byte[] protectedZip(String name, byte[] content, String password)
      throws IOException {
    return ProtectedZip.of(name, content, password);
  }

  /** The first two thirds, as after a broken connection. */
  public static byte[] cutOff(byte[] file) {
    return Arrays.copyOf(file, file.length * 2 / 3);
  }

  /**
   * The harmless text that every virus scanner reports, from eicar.org. Never write it in one piece
   * or store it as a file: scanners would then report this repository.
   */
  public static byte[] virusTest() {
    return String.join(
            "", "X5O!P%@AP[4\\PZX54(P^)7CC)7}$", "EICAR-STANDARD-", "ANTIVIRUS-TEST-FILE!", "$H+H*")
        .getBytes(UTF_8);
  }

  private static List<String> lines(InventedPatient patient) {
    return List.of(
        "Invented Example Clinic",
        "This letter is invented. Nobody in it exists.",
        "Patient: " + patient.name(),
        "Date of birth: " + AUSTRALIAN.format(patient.birth()),
        "Thank you for seeing this patient about a sore left elbow.",
        "Seen on 14/08/2025 by Dr Ottoline Example.");
  }

  private static void addTextPage(PDDocument document, InventedPatient patient) throws IOException {
    PDPage page = new PDPage(PDRectangle.A4);
    document.addPage(page);
    try (PDPageContentStream content = new PDPageContentStream(document, page)) {
      content.beginText();
      content.setFont(new PDType1Font(FontName.HELVETICA), 12);
      content.setLeading(20);
      content.newLineAtOffset(60, 760);
      for (String line : lines(patient)) {
        content.showText(line);
        content.newLine();
      }
      content.endText();
    }
  }

  private static byte[] bytes(PDDocument document) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    document.save(out);
    return out.toByteArray();
  }

  /** An A4 page at 150 dots an inch. */
  private static BufferedImage scan(InventedPatient patient, Look look, long seed) {
    BufferedImage page = new BufferedImage(1240, 1754, BufferedImage.TYPE_BYTE_GRAY);
    Graphics2D pen = page.createGraphics();
    pen.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    pen.setColor(Color.WHITE);
    pen.fillRect(0, 0, page.getWidth(), page.getHeight());
    if (look == Look.CROOKED) {
      pen.rotate(Math.toRadians(4), page.getWidth() / 2.0, page.getHeight() / 2.0);
    }
    pen.setColor(look == Look.FAINT ? new Color(190, 190, 190) : new Color(25, 25, 25));
    pen.setFont(new Font(Font.SERIF, Font.PLAIN, 30));
    int y = 220;
    for (String line : lines(patient)) {
      pen.drawString(line, 140, y);
      y += 60;
    }
    pen.dispose();
    // The dust of a real scanner.
    Random dust = new Random(seed);
    for (int speck = 0; speck < 3_000; speck++) {
      int shade = 150 + dust.nextInt(80);
      page.setRGB(
          dust.nextInt(page.getWidth()),
          dust.nextInt(page.getHeight()),
          new Color(shade, shade, shade).getRGB());
    }
    return page;
  }

  /** Eight letters of each look, half of them about somebody else. */
  static List<String> writeLetters(Path folder) throws IOException {
    Files.createDirectories(folder);
    List<String> names = new ArrayList<>();
    for (Look look : Look.values()) {
      for (int number = 1; number <= 8; number++) {
        boolean wanted = number % 2 == 0;
        String name =
            "%s-%d-%s.pdf"
                .formatted(
                    look.name().toLowerCase(Locale.ROOT), number, wanted ? "patient" : "other");
        InventedPatient patient = wanted ? InventedPatient.ZEBEDEE : InventedPatient.OTHER;
        Files.write(folder.resolve(name), scannedPdf(patient, look, number));
        names.add(name);
      }
    }
    return names;
  }

  /** Makes one file. */
  @FunctionalInterface
  public interface Maker {
    byte[] make() throws IOException;

    default byte[] file() {
      try {
        return make();
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
  }

  static void main(String[] arguments) throws IOException {
    if (arguments.length == 2 && arguments[0].equals("letters")) {
      writeLetters(Path.of(arguments[1]));
      return;
    }
    if (arguments.length != 1 || !KINDS.containsKey(arguments[0])) {
      System.err.println("One of these, or letters and a folder: " + KINDS.keySet());
      System.exit(2);
    }
    try (PrintStream out = new PrintStream(System.out, false, UTF_8)) {
      out.write(KINDS.get(arguments[0]).make());
    }
  }
}
