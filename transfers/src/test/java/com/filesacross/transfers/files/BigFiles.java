package com.filesacross.transfers.files;

import static java.nio.charset.StandardCharsets.ISO_8859_1;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Makes the largest files that are accepted, for the measurement by hand: infra/upload-test. They
 * are written piece by piece, because a library would keep all of it in memory. The patient is
 * always on the last page, so everything before it has to be read.
 */
final class BigFiles {

  private static final long LARGEST = 500_000_000;
  private static final InventedPatient PATIENT = InventedPatient.ZEBEDEE;

  private BigFiles() {}

  /** Pages with one picture each. Nobody unpacks the picture, so it needn't be a real one. */
  static void scannedPdf(OutputStream to, int pages, int pictureBytes, String remark)
      throws IOException {
    Random random = new Random(41);
    byte[] picture = new byte[pictureBytes];
    try (Pdf pdf = new Pdf(to)) {
      pdf.write(remark);
      for (int page = 0; page < pages; page++) {
        random.nextBytes(picture);
        int number =
            pdf.stream(
                "/Type /XObject /Subtype /Image /Width 1240 /Height 1754 /BitsPerComponent 8"
                    + " /ColorSpace /DeviceGray /Filter /DCTDecode",
                picture);
        pdf.page("/XObject << /P " + number + " 0 R >>", "", bytes("/P Do"));
      }
      pdf.page("", "", text(1, true));
    }
  }

  static void textPdf(OutputStream to, int pages) throws IOException {
    byte[] content = text(60, false);
    try (Pdf pdf = new Pdf(to)) {
      for (int page = 1; page < pages; page++) {
        pdf.page("", "", content);
      }
      pdf.page("", "", text(1, true));
    }
  }

  /** One small page whose text becomes this large when it is unpacked. */
  static void onePagePdf(OutputStream to, int megabytes) throws IOException {
    ByteArrayOutputStream packed = new ByteArrayOutputStream();
    try (DeflaterOutputStream out = new DeflaterOutputStream(packed)) {
      byte[] content = text(60, false);
      for (long written = 0; written < megabytes * 1_000_000L; written += content.length) {
        out.write(content);
      }
      out.write(text(1, true));
    }
    try (Pdf pdf = new Pdf(to)) {
      pdf.page("", "/Filter /FlateDecode", packed.toByteArray());
    }
  }

  /** Small PDFs, which are four times as large when they are unpacked. */
  static void zip(OutputStream to, int files, int pictureBytes) throws IOException {
    try (ZipOutputStream zip = new ZipOutputStream(to)) {
      zip.setLevel(Deflater.BEST_SPEED);
      String remark = "%" + " ".repeat(pictureBytes * 3) + "\n";
      for (int file = 0; file < files; file++) {
        zip.putNextEntry(new ZipEntry("letters/" + file + ".pdf"));
        ByteArrayOutputStream pdf = new ByteArrayOutputStream();
        scannedPdf(pdf, 1, pictureBytes, remark);
        pdf.writeTo(zip);
        zip.closeEntry();
      }
    }
  }

  private static byte[] text(int lines, boolean patient) {
    StringBuilder text = new StringBuilder("BT /F 10 Tf 12 TL 50 800 Td\n");
    for (int line = 0; line < lines; line++) {
      text.append("(Seen on 14/08/2025. Invented line ").append(line).append(" of a letter.) '\n");
    }
    if (patient) {
      text.append("(Patient: ").append(PATIENT.name()).append(") '\n");
      text.append("(Date of birth: ").append(PATIENT.birth()).append(") '\n");
    }
    return bytes(text.append("ET").toString());
  }

  private static byte[] bytes(String text) {
    return text.getBytes(ISO_8859_1);
  }

  /** Writes a PDF from the first byte to the last. */
  private static final class Pdf implements AutoCloseable {

    private static final int PAGES = 2;

    private final OutputStream out;
    private final List<Long> starts = new ArrayList<>(List.of(0L, 0L));
    private final StringBuilder pages = new StringBuilder();
    private int count;
    private long at;

    Pdf(OutputStream to) throws IOException {
      out = to;
      write("%PDF-1.7\n");
    }

    void write(String text) throws IOException {
      write(bytes(text));
    }

    private void write(byte[] some) throws IOException {
      out.write(some);
      at += some.length;
    }

    private int begin() throws IOException {
      starts.add(at);
      write(starts.size() + " 0 obj\n");
      return starts.size();
    }

    int stream(String kind, byte[] content) throws IOException {
      int number = begin();
      write("<< /Length " + content.length + " " + kind + " >>\nstream\n");
      write(content);
      write("\nendstream\nendobj\n");
      return number;
    }

    void page(String resources, String kind, byte[] content) throws IOException {
      int text = stream(kind, content);
      int number = begin();
      write(
          "<< /Type /Page /Parent %d 0 R /MediaBox [0 0 595 842] /Contents %d 0 R\n"
              .formatted(PAGES, text));
      write("/Resources << /Font << /F << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> ");
      write(resources + " >> >>\nendobj\n");
      pages.append(number).append(" 0 R\n");
      count++;
    }

    @Override
    public void close() throws IOException {
      starts.set(0, at);
      write("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
      starts.set(1, at);
      write("2 0 obj\n<< /Type /Pages /Count " + count + " /Kids [" + pages + "] >>\nendobj\n");
      long table = at;
      write("xref\n0 " + (starts.size() + 1) + "\n0000000000 65535 f \n");
      for (long start : starts) {
        write("%010d 00000 n \n".formatted(start));
      }
      write("trailer\n<< /Size " + (starts.size() + 1) + " /Root 1 0 R >>\n");
      write("startxref\n" + table + "\n%%EOF\n");
      out.flush();
    }
  }

  /** Writes all of them, about 2.1 GB, into the given folder. */
  static void main(String[] arguments) throws IOException {
    Path folder = Path.of(arguments[0]);
    write(folder, "scans-500-mb.pdf", out -> scannedPdf(out, 1_000, 499_000, ""));
    write(folder, "text-5000-pages.pdf", out -> textPdf(out, 5_000));
    write(folder, "text-500-mb.pdf", out -> textPdf(out, 134_000));
    write(folder, "one-page-10-mb-of-text.pdf", out -> onePagePdf(out, 10));
    write(folder, "one-page-200-mb-of-text.pdf", out -> onePagePdf(out, 200));
    write(folder, "zip-5000-files.zip", out -> zip(out, 5_000, 95_000));
    write(
        folder,
        "zip-one-pdf.zip",
        out -> {
          ZipOutputStream zip = new ZipOutputStream(out);
          zip.setLevel(Deflater.NO_COMPRESSION);
          zip.putNextEntry(new ZipEntry("scans.pdf"));
          Files.copy(folder.resolve("scans-500-mb.pdf"), zip);
          zip.closeEntry();
          zip.finish();
        });
  }

  private interface Content {
    void writeTo(OutputStream out) throws IOException;
  }

  private static void write(Path folder, String name, Content content) throws IOException {
    Path file = folder.resolve(name);
    try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(file), 1 << 20)) {
      content.writeTo(out);
    }
    if (Files.size(file) > LARGEST * 1.01) {
      throw new IllegalStateException(name + " is larger than what is accepted");
    }
    System.out.printf("%s: %,d bytes%n", name, Files.size(file));
  }
}
