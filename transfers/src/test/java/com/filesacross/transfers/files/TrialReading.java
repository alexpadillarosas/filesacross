package com.filesacross.transfers.files;

import static java.nio.charset.StandardCharsets.ISO_8859_1;

import com.filesacross.transfers.filecheck.OwnFonts;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.format.DateTimeFormatter;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

/**
 * Tries what can be read from a file, and how much memory that takes (Story 4.1). It is not the
 * check of the product: that one comes with Stories 4.3 and 4.4 and has more rules.
 */
final class TrialReading {

  enum Found {
    /** The name and the date of birth. */
    BOTH,
    /** There is text, but not both of them in it. */
    NOT_BOTH,
    NO_TEXT,
    /** A PDF with more pages, or more text on one page, than fits in memory. */
    NOT_SEARCHED,
    PASSWORD,
    DAMAGED,
    TOO_MUCH
  }

  /** How much may come out of one file, together with everything inside. */
  record Limits(long bytes, int files, int levels) {
    /** The first values of the plan. */
    static final Limits PLANNED = new Limits(2L << 30, 5_000, 3);
  }

  /** PDFBox keeps every page that it has seen, and all letters of one page at a time. */
  private static final int MOST_PAGES = 20_000;

  private static final int MOST_LETTERS_ON_A_PAGE = 50_000;

  private static final List<DateTimeFormatter> DATES =
      List.of(
          DateTimeFormatter.ISO_LOCAL_DATE,
          DateTimeFormatter.ofPattern("dd/MM/yyyy"),
          DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH));

  static {
    OwnFonts.use();
  }

  private final InventedPatient patient;
  private final Limits limits;
  private final Path folder;
  private final Map<String, Found> results = new LinkedHashMap<>();
  private long bytes;
  private int files;

  private TrialReading(InventedPatient patient, Limits limits, Path folder) {
    this.patient = patient;
    this.limits = limits;
    this.folder = folder;
  }

  /**
   * What was found in the file, and in each file inside it.
   *
   * @param folder where unpacked files lie for a moment
   */
  static Map<String, Found> read(Path file, InventedPatient patient, Limits limits, Path folder)
      throws IOException {
    TrialReading reading = new TrialReading(patient, limits, folder);
    try {
      reading.read(file.getFileName().toString(), file, 0);
    } catch (TooMuchException e) {
      return Map.of(file.getFileName().toString(), Found.TOO_MUCH);
    }
    return reading.results;
  }

  private void read(String name, Path file, int level) throws IOException {
    byte[] start;
    try (InputStream in = Files.newInputStream(file)) {
      start = in.readNBytes(5);
    }
    if (startsWith(start, "PK")) {
      readZip(name, file, level + 1);
    } else if (startsWith(start, "%PDF-")) {
      results.put(name, readPdf(file));
    } else if (startsWith(start, "<?xml")) {
      results.put(name, readXml(file));
    } else {
      results.put(name, Found.NO_TEXT);
    }
  }

  private static boolean startsWith(byte[] start, String expected) {
    return new String(start, ISO_8859_1).startsWith(expected);
  }

  private void readZip(String name, Path file, int level) throws IOException {
    if (level > limits.levels()) {
      throw new TooMuchException();
    }
    try (ZipFile zip = new ZipFile(file.toFile())) {
      Enumeration<? extends ZipEntry> entries = zip.entries();
      while (entries.hasMoreElements()) {
        ZipEntry entry = entries.nextElement();
        if (++files > limits.files()) {
          throw new TooMuchException();
        }
        // Never the name inside the ZIP, which could lead out of the folder.
        Path unpacked = Files.createTempFile(folder, "unpacked", null);
        try {
          unpack(zip, entry, unpacked);
          read(name + "/" + entry.getName(), unpacked, level);
        } catch (EOFException | RuntimeException e) {
          // One damaged file says nothing about the others.
          results.put(name + "/" + entry.getName(), Found.DAMAGED);
        } finally {
          Files.delete(unpacked);
        }
      }
    } catch (ZipException e) {
      results.put(
          name,
          String.valueOf(e.getMessage()).contains("encrypted") ? Found.PASSWORD : Found.DAMAGED);
    }
  }

  private void unpack(ZipFile zip, ZipEntry entry, Path to) throws IOException {
    byte[] buffer = new byte[1 << 16];
    try (InputStream in = zip.getInputStream(entry);
        OutputStream out = Files.newOutputStream(to)) {
      for (int count = in.read(buffer); count >= 0; count = in.read(buffer)) {
        // Counted here, because the size that the ZIP names can be wrong.
        bytes += count;
        if (bytes > limits.bytes()) {
          throw new TooMuchException();
        }
        out.write(buffer, 0, count);
      }
    }
  }

  private Found readPdf(Path file) throws IOException {
    // PDFBox repairs a file that was cut off, and says nothing about the pages that are missing.
    if (!endsAsPdf(file)) {
      return Found.DAMAGED;
    }
    Search search = new Search();
    try (PDDocument document =
        Loader.loadPDF(file.toFile(), IOUtils.createTempFileOnlyStreamCache())) {
      if (document.getNumberOfPages() > MOST_PAGES) {
        return Found.NOT_SEARCHED;
      }
      new PageByPage().writeText(document, search);
    } catch (CrowdedPageException e) {
      return Found.NOT_SEARCHED;
    } catch (InvalidPasswordException e) {
      return Found.PASSWORD;
    } catch (EnoughException e) {
      return Found.BOTH;
    } catch (IOException | RuntimeException e) {
      return Found.DAMAGED;
    }
    return search.found();
  }

  /**
   * Whether the mark for the end is in the last kilobyte. Some programs add a few bytes after it.
   */
  private static boolean endsAsPdf(Path file) throws IOException {
    try (RandomAccessFile in = new RandomAccessFile(file.toFile(), "r")) {
      byte[] end = new byte[(int) Math.min(1_024, in.length())];
      in.seek(in.length() - end.length);
      in.readFully(end);
      return new String(end, ISO_8859_1).contains("%%EOF");
    }
  }

  private Found readXml(Path file) throws IOException {
    XMLInputFactory factory = XMLInputFactory.newFactory();
    // Nothing in the file may name another file or address.
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    Search search = new Search();
    try (InputStream in = Files.newInputStream(file)) {
      XMLStreamReader reader = factory.createXMLStreamReader(in);
      while (reader.hasNext()) {
        if (reader.next() == XMLStreamReader.CHARACTERS) {
          search.write(reader.getTextCharacters(), reader.getTextStart(), reader.getTextLength());
        }
      }
    } catch (EnoughException e) {
      return Found.BOTH;
    } catch (XMLStreamException e) {
      return Found.DAMAGED;
    }
    return search.found();
  }

  /** Stops before one page fills the memory: 60 KB of PDF can hold 10 MB of text. */
  private static final class PageByPage extends PDFTextStripper {

    private int letters;

    @Override
    public void processPage(PDPage page) throws IOException {
      letters = 0;
      super.processPage(page);
    }

    @Override
    protected void processTextPosition(TextPosition text) {
      if (++letters > MOST_LETTERS_ON_A_PAGE) {
        throw new CrowdedPageException();
      }
      super.processTextPosition(text);
    }
  }

  /** Not an IOException, because PDFBox goes on after some of those. */
  private static final class CrowdedPageException extends RuntimeException {
    private static final long serialVersionUID = 1L;
  }

  /** Looks for the patient in text that passes by, and keeps only its last part. */
  private final class Search extends Writer {

    private static final int KEPT = 200;

    private final String name = patient.name().toLowerCase(Locale.ROOT);
    private final List<String> dates =
        DATES.stream().map(form -> form.format(patient.birth()).toLowerCase(Locale.ROOT)).toList();
    private final StringBuilder last = new StringBuilder();
    private boolean anyText;
    private boolean nameFound;
    private boolean dateFound;

    @Override
    public void write(char[] text, int from, int length) throws EnoughException {
      for (int at = from; at < from + length; at++) {
        char one = Character.toLowerCase(text[at]);
        boolean space = Character.isWhitespace(one);
        anyText |= !space;
        if (!space) {
          last.append(one);
        } else if (!last.isEmpty() && last.charAt(last.length() - 1) != ' ') {
          last.append(' ');
        }
        if (last.length() >= 4_096) {
          look();
          last.delete(0, last.length() - KEPT);
        }
      }
    }

    private void look() throws EnoughException {
      nameFound |= last.indexOf(name) >= 0;
      dateFound |= dates.stream().anyMatch(date -> last.indexOf(date) >= 0);
      if (nameFound && dateFound) {
        throw new EnoughException();
      }
    }

    Found found() {
      try {
        look();
      } catch (EnoughException e) {
        return Found.BOTH;
      }
      return anyText ? Found.NOT_BOTH : Found.NO_TEXT;
    }

    @Override
    public void flush() {}

    @Override
    public void close() {}
  }

  /** Both were found, so the rest needn't be read. */
  private static final class EnoughException extends IOException {
    private static final long serialVersionUID = 1L;
  }

  private static final class TooMuchException extends IOException {
    private static final long serialVersionUID = 1L;
  }

  /** Reads one file in a process of its own, for the measurement by hand. */
  static void main(String[] arguments) throws IOException {
    long began = System.nanoTime();
    Map<String, Found> found =
        read(Path.of(arguments[0]), InventedPatient.ZEBEDEE, Limits.PLANNED, Path.of(arguments[1]));
    System.out.printf(
        "%s in %d files, %.1f s%s%n",
        new TreeSet<>(found.values()),
        found.size(),
        (System.nanoTime() - began) / 1e9,
        mostMemory());
  }

  /** The most memory of the whole process so far, where Linux tells it. */
  private static String mostMemory() throws IOException {
    Path status = Path.of("/proc/self/status");
    if (!Files.exists(status)) {
      return "";
    }
    try (var lines = Files.lines(status)) {
      return lines
          .filter(line -> line.startsWith("VmHWM:"))
          .map(line -> ", at most " + Long.parseLong(line.replaceAll("\\D", "")) / 1024 + " MB")
          .findFirst()
          .orElse("");
    }
  }
}
